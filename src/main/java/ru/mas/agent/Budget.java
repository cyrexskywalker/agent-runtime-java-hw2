package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class Budget {
    public long modelRequests = 40;
    public long toolCalls = 120;
    public long sideEffects = 40;
    public long resultBytes = 1_048_576;

    public static Budget limits(Path file) throws Exception {
        JsonNode json = Json.MAPPER.readTree(file.toFile());
        Budget limits = new Budget();
        limits.modelRequests = positive(json, "modelRequests");
        limits.toolCalls = positive(json, "toolCalls");
        limits.sideEffects = positive(json, "sideEffects");
        limits.resultBytes = positive(json, "resultBytes");
        return limits;
    }

    private static long positive(JsonNode json, String name) {
        JsonNode value = json.path(name);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new IllegalArgumentException("Invalid budget limit: " + name);
        }
        return value.asLong();
    }

    static Budget empty() {
        Budget budget = new Budget();
        budget.modelRequests = 0;
        budget.toolCalls = 0;
        budget.sideEffects = 0;
        budget.resultBytes = 0;
        return budget;
    }

    static void model(RunState state) {
        require(state.spent.modelRequests, 1, state.limits.modelRequests, "modelRequests");
        state.spent.modelRequests++;
    }

    static void batch(RunState state, List<RunState.Call> calls) {
        long effects = 0;
        for (RunState.Call call : calls) {
            if (!state.actions.containsKey(call.id) && sideEffect(call)) {
                effects++;
            }
        }
        require(state.spent.toolCalls, calls.size(), state.limits.toolCalls, "toolCalls");
        require(state.spent.sideEffects, effects, state.limits.sideEffects, "sideEffects");
        require(
                state.spent.resultBytes,
                32L * calls.size(),
                state.limits.resultBytes,
                "resultBytes");
        state.spent.toolCalls += calls.size();
        state.spent.sideEffects += effects;
    }

    static void retry(RunState state, RunState.Call call) {
        long effects = 0;
        if (sideEffect(call)) {
            effects = 1;
        }
        require(state.spent.toolCalls, 1, state.limits.toolCalls, "toolCalls");
        require(state.spent.sideEffects, effects, state.limits.sideEffects, "sideEffects");
        state.spent.toolCalls++;
        state.spent.sideEffects += effects;
    }

    static boolean sideEffect(RunState.Call call) {
        if (call.name.equals(Market.INSTALL)) {
            return true;
        }
        Schemas.Tool tool = Schemas.TOOLS.get(call.name);
        return tool != null && tool.sideEffect();
    }

    static void reserveOutput(RunState state, RunState.Call call, int maximum) {
        if (call.outputReserved) {
            return;
        }
        long available = state.limits.resultBytes - state.spent.resultBytes;
        require(state.spent.resultBytes, 32, state.limits.resultBytes, "resultBytes");
        long remainingCalls = Math.max(0, state.queue.size() - state.cursor - 1);
        long availableForCall = available - remainingCalls * 32;
        if (availableForCall < 32) {
            throw new Exhausted("resultBytes");
        }
        call.outputAllowance = (int) Math.min(availableForCall, maximum);
        call.outputReserved = true;
        state.spent.resultBytes += call.outputAllowance;
    }

    static ObjectNode settleOutput(RunState state, RunState.Call call, ObjectNode result) {
        ObjectNode bounded = limit(result, call.outputAllowance);
        state.spent.resultBytes -= call.outputAllowance - bytes(bounded);
        call.outputReserved = false;
        call.outputAllowance = 0;
        return bounded;
    }

    static ObjectNode limit(ObjectNode original, int allowance) {
        ObjectNode result = original.deepCopy();
        if (bytes(result) <= allowance) {
            return result;
        }
        result.put("truncated", true);
        while (bytes(result) > allowance) {
            String longest = null;
            int length = 0;
            List<String> keys = new ArrayList<>();
            result.fieldNames().forEachRemaining(keys::add);
            for (String key : keys) {
                JsonNode value = result.get(key);
                if (value.isTextual() && value.asText().length() > length) {
                    longest = key;
                    length = value.asText().length();
                }
                if (value.isArray() && !value.isEmpty()) {
                    ((com.fasterxml.jackson.databind.node.ArrayNode) value)
                            .remove(value.size() - 1);
                    break;
                }
            }
            if (longest != null) {
                String text = result.path(longest).asText();
                int end = text.offsetByCodePoints(0, text.codePointCount(0, text.length()) / 2);
                result.put(longest, text.substring(0, end));
            } else if (result.path("files").isEmpty()) {
                return Json.obj().put("truncated", true);
            }
        }
        return result;
    }

    static int bytes(JsonNode result) {
        return result.toString().getBytes(StandardCharsets.UTF_8).length;
    }

    private static void require(long spent, long requested, long limit, String name) {
        if (requested > limit - spent) {
            throw new Exhausted(name);
        }
    }

    static final class Exhausted extends RuntimeException {
        Exhausted(String name) {
            super("Budget exhausted: " + name);
        }
    }
}
