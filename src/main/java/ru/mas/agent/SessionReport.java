package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

final class SessionReport {
    static ObjectNode summarize(List<JsonNode> events, boolean doctor) {
        var byRun = new LinkedHashMap<String, List<JsonNode>>();
        for (JsonNode event : events) {
            byRun.computeIfAbsent(event.path("run_id").asText(), id -> new ArrayList<>())
                    .add(event);
        }
        ObjectNode output = counters(events);
        ObjectNode runs = output.putObject("runs");
        for (var entry : byRun.entrySet()) {
            runs.set(entry.getKey(), counters(entry.getValue()));
        }
        if (doctor) {
            var findings = output.putArray("findings");
            for (var entry : byRun.entrySet()) {
                var errors = new LinkedHashMap<String, List<JsonNode>>();
                var reads = new LinkedHashMap<String, List<JsonNode>>();
                for (JsonNode event : entry.getValue()) {
                    JsonNode data = event.path("data");
                    JsonNode result = data.path("result");
                    if (!event.path("type").asText().equals("tool_result")) {
                        continue;
                    }
                    String name = data.path("name").asText();
                    String arguments = data.path("arguments").toString();
                    if (result.hasNonNull("error")) {
                        String key =
                                name
                                        + " "
                                        + arguments
                                        + " "
                                        + result.path("error").asText()
                                        + " "
                                        + result.path("message").asText();
                        errors.computeIfAbsent(key, ignored -> new ArrayList<>()).add(event);
                        continue;
                    }
                    if (name.equals("read_file")
                            && result.path("ok").asBoolean()
                            && !result.path("truncated").asBoolean()) {
                        String key =
                                arguments
                                        + " "
                                        + SkillCatalog.hash(result.path("content").asText());
                        reads.computeIfAbsent(key, ignored -> new ArrayList<>()).add(event);
                    }
                }
                errors.values().stream()
                        .filter(value -> value.size() >= 2)
                        .forEach(
                                value ->
                                        findings.add(
                                                finding(
                                                        entry.getKey(),
                                                        value,
                                                        "repeated_error",
                                                        "Одинаковый инструмент с теми же"
                                                                + " аргументами вернул одинаковую"
                                                                + " ошибку.",
                                                        "Проверить аргументы или сменить инструмент"
                                                                + " после первого отказа.")));
                reads.values().stream()
                        .filter(value -> value.size() >= 2)
                        .forEach(
                                value ->
                                        findings.add(
                                                finding(
                                                        entry.getKey(),
                                                        value,
                                                        "same_content_read",
                                                        "Один путь несколько раз вернул одинаковое"
                                                                + " содержимое. Проверочное чтение"
                                                                + " может быть уместно.",
                                                        "Сверить цель повторов и использовать"
                                                                + " прошлый результат, если новая"
                                                                + " проверка не нужна.")));
            }
            output.put("doctor_model_requests", 0);
            if (events.isEmpty()) {
                output.put("limitation", "Нет событий для разбора.");
            } else {
                output.put(
                        "limitation",
                        "Диагностика опирается на сохранённые события. Расход отдельных действий не"
                                + " оценивается.");
            }
        }
        return output;
    }

    private static ObjectNode counters(List<JsonNode> events) {
        var skills = new LinkedHashMap<String, Integer>();
        var tools = new LinkedHashMap<String, Integer>();
        var mcp = new LinkedHashMap<String, Integer>();
        long input = 0;
        long output = 0;
        int knownInput = 0;
        int knownOutput = 0;
        int requests = 0;
        int errors = 0;
        for (JsonNode event : events) {
            JsonNode data = event.path("data");
            switch (event.path("type").asText()) {
                case "skill_loaded" -> skills.merge(data.path("name").asText(), 1, Integer::sum);
                case "tool_call" -> {
                    tools.merge(data.path("name").asText(), 1, Integer::sum);
                    if (data.has("server")) {
                        mcp.merge(
                                data.path("server").asText() + "/" + data.path("tool").asText(),
                                1,
                                Integer::sum);
                    }
                }
                case "model_request" -> requests++;
                case "model_usage" -> {
                    if (data.path("input_tokens").isIntegralNumber()) {
                        input += data.path("input_tokens").asLong();
                        knownInput++;
                    }
                    if (data.path("output_tokens").isIntegralNumber()) {
                        output += data.path("output_tokens").asLong();
                        knownOutput++;
                    }
                }
                case "tool_result" -> {
                    if (data.path("result").hasNonNull("error")) {
                        errors++;
                    }
                }
                case "model_error", "mcp_error", "skill_error" -> errors++;
                default -> {}
            }
        }
        ObjectNode result =
                Json.obj()
                        .put("model_requests", requests)
                        .put("errors", errors)
                        .put("unique_skills", skills.size())
                        .put("unique_tools", tools.size());
        result.set("input_tokens", usage(input, knownInput, requests));
        result.set("output_tokens", usage(output, knownOutput, requests));
        result.set("skill_activations", Json.MAPPER.valueToTree(skills));
        result.set("tools", Json.MAPPER.valueToTree(tools));
        result.set("mcp_calls", Json.MAPPER.valueToTree(mcp));
        return result;
    }

    private static ObjectNode usage(long total, int known, int count) {
        ObjectNode result = Json.obj().put("requests_with_usage", known);
        if (known == 0) {
            return result.put("status", "unknown").putNull("total");
        }
        if (known < count) {
            return result.put("status", "partial").put("total", total);
        }
        return result.put("status", "complete").put("total", total);
    }

    private static ObjectNode finding(
            String run, List<JsonNode> events, String type, String detail, String suggestion) {
        ObjectNode result =
                Json.obj()
                        .put("run_id", run)
                        .put("type", type)
                        .put("count", events.size())
                        .put("detail", detail)
                        .put("suggestion", suggestion);
        var ids = result.putArray("event_ids");
        events.forEach(event -> ids.add(event.path("id").asText()));
        return result;
    }
}
