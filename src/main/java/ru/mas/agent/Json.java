package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;

final class Json {
    static final ObjectMapper MAPPER =
            new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    static ObjectNode obj() {
        return MAPPER.createObjectNode();
    }

    static ArrayNode array() {
        return MAPPER.createArrayNode();
    }

    static JsonNode parse(String value) throws IOException {
        return MAPPER.readTree(value);
    }

    static ObjectNode message(String role, String content) {
        return obj().put("role", role).put("content", content);
    }

    static ObjectNode error(String code, String message) {
        return obj().put("ok", false).put("error", code).put("message", message);
    }
}
