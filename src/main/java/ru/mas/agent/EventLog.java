package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.UUID;

final class EventLog {
    private static final String[] KEY_NAMES = {"OPENAI_API_KEY", "GROQ_API_KEY"};

    static String redact(String text) {
        if (text == null) {
            return null;
        }
        for (String name : KEY_NAMES) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                text = text.replace(value, "[redacted]");
            }
        }
        return text.replaceAll("(?:gsk_|sk-)[A-Za-z0-9_-]{16,}", "[redacted]");
    }

    static synchronized void add(Path directory, RunState state, String type, JsonNode data)
            throws IOException {
        if (state.sessionId == null) {
            return;
        }
        ObjectNode event =
                Json.obj()
                        .put("id", UUID.randomUUID().toString())
                        .put("time", Instant.now().toString())
                        .put("type", type)
                        .put("session_id", state.sessionId)
                        .put("run_id", state.runId);
        event.set("data", data);
        Files.writeString(
                directory.resolve("events.jsonl"),
                redact(event.toString()) + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        if (System.console() != null) {
            System.out.println("[" + type + "] " + redact(data.path("name").asText("")));
        }
    }

    static ObjectNode call(RunState.Call call) {
        ObjectNode data = Json.obj().put("name", call.name).put("tool_call_id", call.id);
        data.set("arguments", call.arguments);
        String[] qualified = call.name.split("__", 3);
        if (qualified.length == 3 && qualified[0].equals("mcp")) {
            data.put("server", qualified[1]).put("tool", qualified[2]);
        }
        return data;
    }
}
