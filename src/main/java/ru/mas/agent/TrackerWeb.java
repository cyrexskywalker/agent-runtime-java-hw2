package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

final class TrackerWeb {
    private final String host;
    private final Set<String> busy = ConcurrentHashMap.newKeySet();

    private TrackerWeb(int port) {
        this.host = "127.0.0.1:" + port;
    }

    static void start(String[] args) throws Exception {
        int port = 8765;
        if (args.length == 2) {
            port = Integer.parseInt(args[1]);
        } else if (args.length > 2) {
            throw new IllegalArgumentException("web [PORT]");
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        TrackerWeb web = new TrackerWeb(server.getAddress().getPort());
        server.createContext("/", web::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        System.out.println("http://" + web.host);
        var report = Market.check(TrackerSession.settings(), false);
        if (report.has("news")) {
            System.out.println("[market] " + report);
        }
    }

    private void handle(HttpExchange request) throws IOException {
        try (request) {
            try {
                if (!host.equals(request.getRequestHeaders().getFirst("Host"))) {
                    send(request, 403, "text/plain", "Forbidden host");
                    return;
                }
                String path = request.getRequestURI().getPath();
                boolean post = request.getRequestMethod().equals("POST");
                if (post
                        && !("http://" + host)
                                .equals(request.getRequestHeaders().getFirst("Origin"))) {
                    send(request, 403, "text/plain", "Forbidden origin");
                    return;
                }
                if (!post && !request.getRequestMethod().equals("GET")) {
                    send(request, 405, "text/plain", "Method not allowed");
                    return;
                }
                if (path.equals("/") && !post) {
                    try (var stream = TrackerWeb.class.getResourceAsStream("/tracker.html")) {
                        if (stream == null) {
                            throw new IOException("Missing interface resource");
                        }
                        send(
                                request,
                                200,
                                "text/html",
                                new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                    }
                    return;
                }
                JsonNode data = Json.obj();
                if (post) {
                    byte[] bytes = request.getRequestBody().readNBytes(32769);
                    if (bytes.length > 32768) {
                        throw new IllegalArgumentException("Запрос слишком большой");
                    }
                    data = Json.parse(new String(bytes, StandardCharsets.UTF_8));
                    if (!data.isObject()) {
                        throw new IllegalArgumentException("Ожидается JSON-объект");
                    }
                }
                JsonNode answer = route(path, data, post);
                send(request, 200, "application/json", answer.toString());
            } catch (Exception e) {
                String error = EventLog.redact(e.getMessage());
                send(request, 400, "application/json", Json.obj().put("error", error).toString());
            }
        }
    }

    private JsonNode route(String path, JsonNode data, boolean post) throws Exception {
        ObjectNode settings = TrackerSession.settings();
        if (path.equals("/api/settings")) {
            if (post) {
                settings = validate(data);
                TrackerSession.saveSettings(settings);
                Market.check(settings, false);
            }
            return settings;
        }
        if (path.equals("/api/sessions") && !post) {
            var list = Json.array();
            if (Files.isDirectory(TrackerSession.DATA)) {
                try (var paths = Files.list(TrackerSession.DATA)) {
                    paths.filter(Files::isDirectory)
                            .map(p -> p.getFileName().toString())
                            .filter(name -> name.matches("[a-f0-9-]{36}"))
                            .sorted()
                            .forEach(list::add);
                }
            }
            return list;
        }
        if (path.equals("/api/new") && post) {
            String id = UUID.randomUUID().toString();
            new TrackerSession(TrackerSession.DATA, id, null, settings);
            return Json.obj().put("id", id);
        }
        if (path.equals("/api/market") && post) {
            return Market.command(settings, "/market " + data.path("command").asText());
        }
        if (path.equals("/api/eval") && post) {
            Path output = TrackerSession.DATA.resolve("eval");
            EvalJobs.start(output, null, null, null);
            return Json.obj().put("status", "running");
        }
        if (path.equals("/api/eval") && !post) {
            return evalReport(TrackerSession.DATA.resolve("eval"));
        }
        if (path.startsWith("/api/eval/") && !post) {
            String key = path.substring("/api/eval/".length());
            if (!key.matches("[a-z0-9-]{1,110}")) {
                throw new IllegalArgumentException("Некорректный номер сравнения");
            }
            return evalReport(TrackerSession.DATA.resolve("market/checks").resolve(key));
        }
        if (path.equals("/api/tools") && !post) {
            RunState probe = new RunState();
            probe.policyPath = Path.of("tracker-policy.json").toRealPath().toString();
            if (settings.path("mcp").isObject()) {
                probe.mcpConfig = (ObjectNode) settings.path("mcp");
            }
            McpClient.discover(probe, TrackerSession.DATA);
            ObjectNode result = Json.obj();
            result.set("enabled", probe.mcpConfig);
            result.set("tools", probe.extraTools);
            result.set(
                    "policy",
                    Json.MAPPER.readTree(Path.of(probe.policyPath).toFile()).path("mcpServers"));
            return result;
        }
        if (path.startsWith("/api/session/")) {
            String id = UUID.fromString(path.substring("/api/session/".length())).toString();
            if (!Files.isDirectory(TrackerSession.DATA.resolve(id))) {
                throw new IllegalArgumentException("Сессия не найдена");
            }
            var session = new TrackerSession(TrackerSession.DATA, id, null, settings);
            if (post) {
                if (!busy.add(id)) {
                    throw new IllegalStateException("Запуск уже выполняется");
                }
                try {
                    String action = data.path("action").asText();
                    RunState state;
                    if (action.equals("send")) {
                        Market.check(settings, false);
                        state =
                                session.send(
                                        data.path("text").asText(),
                                        "safe",
                                        Path.of("skills"),
                                        new HttpModelClient());
                    } else {
                        state =
                                session.action(
                                        action, data.path("text").asText(), new HttpModelClient());
                    }
                    return Json.obj().put("status", state.status);
                } finally {
                    busy.remove(id);
                }
            }
            var events = session.events();
            ObjectNode result = Json.obj();
            result.set("events", Json.MAPPER.valueToTree(events));
            result.set("stats", SessionReport.summarize(events, true));
            return result;
        }
        throw new IllegalArgumentException("Операция не найдена");
    }

    private static ObjectNode evalReport(Path directory) throws IOException {
        ObjectNode result = Json.obj();
        for (String file : Set.of("decision.json", "results.json", "summary.md", "runner.log")) {
            Path path = directory.resolve(file);
            if (!Files.isRegularFile(path)) {
                continue;
            }
            if (file.endsWith(".json")) {
                result.set(file, Json.MAPPER.readTree(path.toFile()));
            } else {
                result.put(file, EventLog.redact(Files.readString(path)));
            }
        }
        return result;
    }

    private static ObjectNode validate(JsonNode input) throws IOException {
        ObjectNode output = Json.obj();
        for (String flag : Set.of("skillsEnabled", "autoUpdate", "marketCheck")) {
            if (!input.path(flag).isBoolean()) {
                throw new IllegalArgumentException("Требуется логическая настройка " + flag);
            }
            output.set(flag, input.path(flag));
        }
        String version = input.path("marketVersion").asText();
        if (!version.matches("v[0-9]{1,3}")) {
            throw new IllegalArgumentException("Укажите версию каталога, например v1");
        }
        output.put("marketVersion", version);
        ObjectNode mcp = output.putObject("mcp");
        JsonNode known =
                Json.MAPPER.readTree(Path.of("tracker-policy.json").toFile()).path("mcpServers");
        for (var item : input.path("mcp").properties()) {
            if (!known.has(item.getKey()) || !item.getValue().isBoolean()) {
                throw new IllegalArgumentException(
                        "Неизвестный MCP сервер или недопустимое значение");
            }
            mcp.set(item.getKey(), item.getValue());
        }
        var disabled = output.putArray("disabledSkills");
        for (JsonNode item : input.path("disabledSkills")) {
            String name = item.asText();
            if (!name.matches("[a-z0-9]+(?:-[a-z0-9]+)*") || name.length() > 64) {
                throw new IllegalArgumentException("Неверное имя отключённого скилла");
            }
            disabled.add(name);
        }
        return output;
    }

    private static void send(HttpExchange request, int status, String type, String value)
            throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        var headers = request.getResponseHeaders();
        headers.set("Content-Type", type + "; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        request.sendResponseHeaders(status, bytes.length);
        request.getResponseBody().write(bytes);
    }
}
