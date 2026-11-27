package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.Map;

/** Validates the JSON Schema subset used by tool definitions. */
final class Schemas {
    record Tool(String name, String description, ObjectNode schema, boolean sideEffect) {}

    static final Map<String, Tool> TOOLS = new LinkedHashMap<>();

    static {
        add(
                "list_files",
                "List direct children of an allowed directory; paths are relative to workspace.",
                object("path", string()),
                false);
        add("read_file", "Read a UTF-8 file inside workspace.", object("path", string()), false);
        add(
                "write_file",
                "Create or replace a UTF-8 file. Parent directory must exist.",
                object("path", string(), "content", string()),
                true);
        add(
                "delete_file",
                "Delete a single regular file; always requires user approval.",
                object("path", string()),
                true);
        add(
                "Bash",
                "Execute an exact allowed simple Bash command in cwd relative to workspace.",
                object("command", string(), "cwd", string()),
                true);
        add(
                "submit_plan",
                "Submit a structured plan and wait for explicit user approval. Planning phase"
                        + " only.",
                object(
                        "goal",
                        string(),
                        "steps",
                        array(
                                object(
                                        "id", string(),
                                        "description", string(),
                                        "dependencies", array(string()),
                                        "tools", array(string()),
                                        "verification",
                                                array(
                                                        object(
                                                                "tool", string(), "target",
                                                                string())))),
                        "risks",
                        array(string()),
                        "assumptions",
                        array(string()),
                        "completionCriterion",
                        string()),
                false);
    }

    private static void add(String name, String description, ObjectNode schema, boolean effect) {
        TOOLS.put(name, new Tool(name, description, schema, effect));
    }

    static ObjectNode string() {
        return Json.obj().put("type", "string");
    }

    static ObjectNode array(ObjectNode item) {
        ObjectNode n = Json.obj().put("type", "array");
        n.set("items", item);

        return n;
    }

    static ObjectNode object(Object... pairs) {
        ObjectNode n = Json.obj().put("type", "object").put("additionalProperties", false);
        ObjectNode props = Json.obj();
        ArrayNode required = Json.array();

        for (int i = 0; i < pairs.length; i += 2) {
            String key = (String) pairs[i];
            props.set(key, (JsonNode) pairs[i + 1]);
            required.add(key);
        }

        n.set("properties", props);
        n.set("required", required);

        return n;
    }

    static Tool validate(String name, JsonNode args) {
        Tool tool = TOOLS.get(name);

        if (tool == null) {
            throw new IllegalArgumentException("Unknown tool: " + name);
        }

        validateNode(tool.schema(), args, "arguments");

        if (name.equals("submit_plan")) {
            if (args.path("goal").asText().isBlank()
                    || args.path("steps").isEmpty()
                    || args.path("completionCriterion").asText().isBlank()) {
                throw new IllegalArgumentException(
                        "Plan must have a goal, steps and completion criterion");
            }

            for (JsonNode step : args.path("steps")) {
                if (step.path("description").asText().isBlank() || step.path("tools").isEmpty()) {
                    throw new IllegalArgumentException("Each step needs a description and tools");
                }

                for (JsonNode t : step.path("tools")) {
                    if (!TOOLS.containsKey(t.asText()) || t.asText().equals("submit_plan")) {
                        throw new IllegalArgumentException("Unknown execution tool in plan: " + t);
                    }
                }
            }
        }

        if (name.equals("submit_plan")) {
            TaskScheduler.parse(args);
        }
        return tool;
    }

    static void validateNode(JsonNode schema, JsonNode value, String at) {
        if (value == null) {
            throw new IllegalArgumentException("Missing " + at);
        }

        if (schema.has("enum")
                && !java.util.stream.StreamSupport.stream(schema.path("enum").spliterator(), false)
                        .anyMatch(value::equals)) {
            throw new IllegalArgumentException(at + " is outside enum");
        }
        switch (schema.path("type").asText()) {
            case "integer", "number", "boolean" -> {
                String type = schema.path("type").asText();
                if ((type.equals("integer") && !value.isIntegralNumber())
                        || (type.equals("number") && !value.isNumber())
                        || (type.equals("boolean") && !value.isBoolean())) {
                    throw new IllegalArgumentException(at + " must be " + type);
                }
            }
            case "string" -> {
                if (!value.isTextual()) {
                    throw new IllegalArgumentException(at + " must be string");
                }
            }

            case "object" -> {
                if (!value.isObject()) {
                    throw new IllegalArgumentException(at + " must be object");
                }

                for (JsonNode key : schema.path("required")) {
                    if (!value.has(key.asText())) {
                        throw new IllegalArgumentException("Missing " + at + "." + key.asText());
                    }
                }

                value.fieldNames()
                        .forEachRemaining(
                                key -> {
                                    if (!schema.path("properties").has(key)) {
                                        throw new IllegalArgumentException(
                                                "Unexpected " + at + "." + key);
                                    }

                                    validateNode(
                                            schema.path("properties").path(key),
                                            value.get(key),
                                            at + "." + key);
                                });
            }

            case "array" -> {
                if (!value.isArray()) {
                    throw new IllegalArgumentException(at + " must be array");
                }

                for (JsonNode item : value) {
                    validateNode(schema.path("items"), item, at + "[]");
                }
            }

            default -> throw new IllegalStateException("Unsupported schema type");
        }
    }

    static ObjectNode definition(String name, String description, JsonNode schema) {
        ObjectNode function = Json.obj().put("name", name).put("description", description);
        function.set("parameters", schema);
        ObjectNode wrapper = Json.obj().put("type", "function");
        wrapper.set("function", function);
        return wrapper;
    }

    static ArrayNode definitions() {
        ArrayNode result = Json.array();

        for (Tool tool : TOOLS.values()) {
            result.add(definition(tool.name(), tool.description(), tool.schema()));
        }

        return result;
    }
}
