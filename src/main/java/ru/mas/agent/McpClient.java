package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class McpClient implements AutoCloseable {
    private static final int MAX_LINE = 65536;
    private final Process process;
    private final BufferedWriter writer;
    private int requestId;

    private McpClient(Path policy, JsonNode server) throws IOException {
        List<String> argv = new ArrayList<>();
        for (JsonNode value : server.path("argv")) {
            if (!value.isTextual() || value.asText().isBlank()) {
                throw new IOException("Invalid MCP launch command in policy");
            }
            argv.add(value.asText());
        }
        if (argv.isEmpty()) {
            throw new IOException("MCP server launch command is missing");
        }
        Path base = policy.getParent();
        Path cwd = base.resolve(server.path("directory").asText(".")).toRealPath();
        if (!cwd.startsWith(base) || !Files.isDirectory(cwd)) {
            throw new IOException("MCP launch directory must stay under policy directory");
        }
        ProcessBuilder launch = new ProcessBuilder(argv).directory(cwd.toFile());
        launch.environment().clear();
        launch.environment().put("PATH", "/usr/local/bin:/opt/homebrew/bin:/usr/bin:/bin");
        launch.redirectError(ProcessBuilder.Redirect.DISCARD);
        process = launch.start();
        writer =
                new BufferedWriter(
                        new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
    }

    static String[] qualified(String name) {
        String[] parts = name.split("__", 3);
        if (parts.length != 3
                || !parts[0].equals("mcp")
                || !parts[1].matches("[a-zA-Z0-9-]+")
                || !parts[2].matches("[a-zA-Z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid MCP tool name");
        }
        return parts;
    }

    static void discover(RunState state, Path log) throws IOException {
        for (String name :
                state.mcpConfig.properties().stream()
                        .map(java.util.Map.Entry::getKey)
                        .sorted()
                        .toList()) {
            try {
                Path policy = Path.of(state.policyPath);
                JsonNode server = server(state, name);
                try (McpClient client = new McpClient(policy, server)) {
                    client.initialize();
                    String cursor = null;
                    for (int page = 0; page < 8; page++) {
                        ObjectNode params = Json.obj();
                        if (cursor != null) {
                            params.put("cursor", cursor);
                        }
                        JsonNode result = client.request("tools/list", params);
                        for (JsonNode item : result.path("tools")) {
                            String tool = item.path("name").asText();
                            String full = "mcp__" + name + "__" + tool;
                            if (full.length() <= 64
                                    && tool.matches("[a-zA-Z0-9_-]+")
                                    && allowed(server, tool)
                                    && supportedSchema(item.path("inputSchema"))) {
                                state.extraTools.add(
                                        Schemas.definition(
                                                full,
                                                item.path("description").asText(),
                                                item.path("inputSchema")));
                                EventLog.add(
                                        log,
                                        state,
                                        "mcp_discovered",
                                        Json.obj()
                                                .put("server", name)
                                                .put("tool", tool)
                                                .put("name", full));
                            }
                        }
                        cursor = result.path("nextCursor").asText(null);
                        if (cursor == null) {
                            break;
                        }
                    }
                }
            } catch (Exception e) {
                EventLog.add(
                        log,
                        state,
                        "mcp_error",
                        Json.obj()
                                .put("server", name)
                                .put("name", name)
                                .put("error", e.getMessage()));
            }
        }
    }

    static JsonNode server(RunState state, String name) throws IOException {
        if (!name.matches("[a-zA-Z0-9-]{1,24}") || !state.mcpConfig.path(name).asBoolean()) {
            throw new IOException("MCP server is disabled");
        }
        JsonNode server =
                Json.MAPPER
                        .readTree(Path.of(state.policyPath).toFile())
                        .path("mcpServers")
                        .path(name);
        if (!server.isObject()) {
            throw new IOException("MCP server is not allowed by policy: " + name);
        }
        return server;
    }

    static boolean allowed(JsonNode server, String tool) {
        boolean allow = false;
        for (JsonNode value : server.path("allow")) {
            allow |= value.asText().equals(tool);
        }
        for (JsonNode value : server.path("deny")) {
            if (value.asText().equals(tool)) {
                return false;
            }
        }
        return allow;
    }

    private static boolean supportedSchema(JsonNode schema) {
        Set<String> keys =
                Set.of(
                        "type",
                        "description",
                        "title",
                        "properties",
                        "required",
                        "additionalProperties",
                        "items",
                        "enum",
                        "$schema",
                        "default");
        if (!schema.isObject()
                || !schema.properties().stream().allMatch(item -> keys.contains(item.getKey()))) {
            return false;
        }
        return switch (schema.path("type").asText()) {
            case "object" ->
                    !schema.path("additionalProperties").isObject()
                            && schema.path("properties").properties().stream()
                                    .allMatch(item -> supportedSchema(item.getValue()));
            case "array" -> supportedSchema(schema.path("items"));
            case "string", "boolean", "integer", "number" -> true;
            default -> false;
        };
    }

    static ObjectNode call(RunState state, RunState.Call call) throws Exception {
        String[] parts = qualified(call.name);
        JsonNode server = server(state, parts[1]);
        if (!allowed(server, parts[2])) {
            throw new IOException("MCP tool denied by policy");
        }
        try (McpClient client = new McpClient(Path.of(state.policyPath), server)) {
            client.initialize();
            ObjectNode params = Json.obj().put("name", parts[2]);
            params.set("arguments", call.arguments);
            JsonNode result = client.request("tools/call", params);
            ObjectNode wrapped = Json.obj().put("ok", !result.path("isError").asBoolean());
            wrapped.set("mcp", result);
            if (!wrapped.path("ok").asBoolean()) {
                wrapped.put("error", "MCP_TOOL_ERROR");
            }
            return wrapped;
        }
    }

    private void initialize() throws Exception {
        ObjectNode params = Json.obj().put("protocolVersion", "2025-06-18");
        params.set("capabilities", Json.obj());
        params.set("clientInfo", Json.obj().put("name", "agent-runtime").put("version", "2"));
        JsonNode result = request("initialize", params);
        if (!Set.of("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")
                        .contains(result.path("protocolVersion").asText())
                || !result.path("capabilities").has("tools")) {
            throw new IOException("Unsupported MCP protocol or server has no tools");
        }
        send(Json.obj().put("jsonrpc", "2.0").put("method", "notifications/initialized"));
    }

    private void send(ObjectNode message) throws IOException {
        writer.write(message.toString());
        writer.newLine();
        writer.flush();
    }

    private JsonNode request(String method, ObjectNode params) throws Exception {
        int id = ++requestId;
        ObjectNode request = Json.obj().put("jsonrpc", "2.0").put("id", id).put("method", method);
        request.set("params", params);
        if (request.toString().getBytes(StandardCharsets.UTF_8).length > MAX_LINE) {
            throw new IOException("MCP request exceeds the configured maximum");
        }
        var reader = Executors.newVirtualThreadPerTaskExecutor();
        try {
            var response =
                    reader.submit(
                            () -> {
                                send(request);
                                return receive(id);
                            });
            return response.get(4, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            close();
            throw new IOException("MCP timeout in " + method);
        } catch (ExecutionException e) {
            throw new IOException("MCP " + method + ": " + e.getCause().getMessage());
        } finally {
            reader.shutdownNow();
        }
    }

    private JsonNode receive(int id) throws IOException {
        InputStream stream = process.getInputStream();
        for (int attempt = 0; attempt < 32; attempt++) {
            var line = new java.io.ByteArrayOutputStream();
            int ch;
            while ((ch = stream.read()) != '\n' && ch != -1) {
                if (line.size() >= MAX_LINE) {
                    throw new IOException("MCP response exceeds the configured maximum");
                }
                line.write(ch);
            }
            if (ch == -1) {
                throw new IOException("MCP server closed stdout");
            }
            JsonNode message = Json.parse(EventLog.redact(line.toString(StandardCharsets.UTF_8)));
            if (message.path("id").asInt(-1) != id) {
                continue;
            }
            if (message.has("error")) {
                throw new IOException(
                        "JSON-RPC error " + message.path("error").path("code").asText());
            }
            if (!message.path("result").isObject()) {
                throw new IOException("MCP result is missing");
            }
            return message.path("result");
        }
        throw new IOException("MCP sent too many unrelated messages");
    }

    @Override
    public void close() {
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (RuntimeException restricted) {
            // Some execution environments prohibit process enumeration.
        } finally {
            process.destroyForcibly();
        }
    }
}
