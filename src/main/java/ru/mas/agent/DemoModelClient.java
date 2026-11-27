package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Deterministic tool-calling client without API requests. */
final class DemoModelClient implements ModelClient {
    static final String FIXED =
            """
            def calculate_total(prices: list[float], discount_percent: float) -> float:
                if not 0 <= discount_percent <= 100:
                    raise ValueError("discount_percent must be between 0 and 100")
                return sum(prices) * (1 - discount_percent / 100)
            """;

    public ObjectNode respond(RunState state) {
        for (JsonNode message : state.messages) {
            if (message.path("role").asText().equals("tool")) {
                try {
                    JsonNode result = Json.parse(message.path("content").asText());

                    if (!result.path("ok").asBoolean()) {
                        return Json.message(
                                "assistant",
                                "Демо-сценарий остановлен: инструмент вернул отказ или ошибку."
                                        + " Исправление не подтверждено.");
                    }
                } catch (Exception ignored) {
                }
            }
        }

        if (!used(state, "list_files")) {
            return calls(call(state, "list", "list_files", Json.obj().put("path", ".")));
        }

        if (!used(state, "read_file") || "inspect".equals(state.currentTaskId)) {
            return calls(
                    call(state, "read-order", "read_file", Json.obj().put("path", "order.py")),
                    call(
                            state,
                            "read-tests",
                            "read_file",
                            Json.obj().put("path", "test_order.py")));
        }

        if (state.phase.equals("PLAN")) {
            return calls(call(state, "plan", "submit_plan", examplePlan()));
        }

        if (!used(state, "write_file")) {
            return calls(
                    call(
                            state,
                            "write",
                            "write_file",
                            Json.obj().put("path", "order.py").put("content", FIXED)));
        }

        if (!used(state, "Bash")) {
            return calls(
                    call(
                            state,
                            "tests",
                            "Bash",
                            Json.obj()
                                    .put("command", "python3 -B -m unittest -v")
                                    .put("cwd", ".")));
        }

        return Json.message(
                "assistant",
                "Демо-сценарий завершён: расчёт исправлен, Bash запустил тесты успешно."
                        + " test_order.py не изменён.");
    }

    static ObjectNode examplePlan() {
        ObjectNode plan =
                Json.obj()
                        .put("goal", "Исправить расчёт заказа без изменения тестов")
                        .put(
                                "completionCriterion",
                                "Оба исходных теста проходят; test_order.py неизменён");
        ArrayNode steps = Json.array();
        ObjectNode read = Json.obj().put("description", "Изучить реализацию и тесты");
        read.set("tools", Json.array().add("list_files").add("read_file"));
        read.put("id", "inspect");
        read.set("dependencies", Json.array());
        read.set(
                "verification",
                Json.array()
                        .add(Json.obj().put("tool", "read_file").put("target", "order.py"))
                        .add(Json.obj().put("tool", "read_file").put("target", "test_order.py")));
        steps.add(read);
        ObjectNode write =
                Json.obj()
                        .put(
                                "description",
                                "Добавить проверку скидки и корректный процентный расчёт");
        write.set("tools", Json.array().add("write_file"));
        write.put("id", "fix");
        write.set("dependencies", Json.array().add("inspect"));
        write.set(
                "verification",
                Json.array().add(Json.obj().put("tool", "write_file").put("target", "order.py")));
        steps.add(write);
        ObjectNode test = Json.obj().put("description", "Запустить исходные тесты");
        test.set("tools", Json.array().add("Bash"));
        test.put("id", "test");
        test.set("dependencies", Json.array().add("fix"));
        test.set(
                "verification",
                Json.array()
                        .add(
                                Json.obj()
                                        .put("tool", "Bash")
                                        .put("target", "python3 -B -m unittest -v")));
        steps.add(test);
        plan.set("steps", steps);
        plan.set("risks", Json.array().add("Bash исполняет код проекта с правами пользователя"));
        plan.set("assumptions", Json.array().add("Python 3 доступен; проект не содержит секретов"));

        return plan;
    }

    private boolean used(RunState state, String name) {
        return state.actions.values().stream()
                .anyMatch(a -> a.call.name.equals(name) && a.status.equals("COMPLETED"));
    }

    private ObjectNode call(RunState state, String suffix, String name, ObjectNode args) {
        return functionCall("demo-" + state.messages.size() + "-" + suffix, name, args);
    }

    static ObjectNode functionCall(String id, String name, JsonNode args) {
        ObjectNode call = Json.obj().put("id", id).put("type", "function");
        call.set("function", Json.obj().put("name", name).put("arguments", args.toString()));

        return call;
    }

    static ObjectNode calls(ObjectNode... calls) {
        ObjectNode response = Json.obj().put("role", "assistant");
        response.putNull("content");
        ArrayNode items = Json.array();

        for (ObjectNode call : calls) {
            items.add(call);
        }

        response.set("tool_calls", items);

        return response;
    }
}
