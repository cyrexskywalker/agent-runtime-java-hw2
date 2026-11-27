package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class TaskScheduler {
    static Map<String, RunState.Task> parse(JsonNode plan) {
        Map<String, RunState.Task> tasks = new LinkedHashMap<>();
        for (JsonNode step : plan.path("steps")) {
            RunState.Task task = new RunState.Task();
            task.id = step.path("id").asText();
            task.description = step.path("description").asText();
            if (!task.id.matches("[A-Za-z0-9_-]{1,64}") || tasks.containsKey(task.id)) {
                throw new IllegalArgumentException("Task ids must be unique: " + task.id);
            }
            step.path("dependencies").forEach(node -> task.dependencies.add(node.asText()));
            step.path("tools").forEach(node -> task.tools.add(node.asText()));
            for (JsonNode verification : step.path("verification")) {
                String tool = verification.path("tool").asText();
                if (!task.tools.contains(tool) || verification.path("target").asText().isBlank()) {
                    throw new IllegalArgumentException("Invalid verification for task " + task.id);
                }
                task.verification.add(verification.deepCopy());
            }
            if (task.verification.isEmpty()) {
                throw new IllegalArgumentException(
                        "Task needs runtime-verifiable evidence: " + task.id);
            }
            tasks.put(task.id, task);
        }
        Set<String> resolved = new HashSet<>();
        while (resolved.size() < tasks.size()) {
            int before = resolved.size();
            for (RunState.Task task : tasks.values()) {
                if (!tasks.keySet().containsAll(task.dependencies)) {
                    throw new IllegalArgumentException("Unknown dependency in task " + task.id);
                }
                if (resolved.containsAll(task.dependencies)) {
                    resolved.add(task.id);
                }
            }
            if (before == resolved.size()) {
                throw new IllegalArgumentException("Task dependencies contain a cycle");
            }
        }
        return tasks;
    }

    static void implicit(RunState state) {
        RunState.Task task = new RunState.Task();
        task.id = "execute";
        task.description = "Выполнить запрос";
        task.implicit = true;
        task.tools.addAll(Schemas.TOOLS.keySet());
        task.tools.remove("submit_plan");
        state.tasks.put(task.id, task);
    }

    static void advance(RunState state, boolean finalAnswer) {
        if (state.phase.equals("PLAN")) {
            return;
        }
        RunState.Task current = state.tasks.get(state.currentTaskId);
        if (current != null && satisfied(current) && (!current.implicit || finalAnswer)) {
            current.status = "COMPLETED";
            state.currentTaskId = null;
        }
        if (state.currentTaskId != null) {
            return;
        }
        for (RunState.Task task : state.tasks.values()) {
            boolean ready =
                    task.dependencies.stream()
                            .allMatch(id -> state.tasks.get(id).status.equals("COMPLETED"));
            if (task.status.equals("PENDING") && ready) {
                task.status = "RUNNING";
                state.currentTaskId = task.id;
                state.messages.add(
                        Json.message(
                                "user",
                                "Current task: "
                                        + task.id
                                        + ". "
                                        + task.description
                                        + ". Required evidence: "
                                        + task.verification
                                        + ". Use tools for this task only."));
                return;
            }
        }
    }

    static void check(RunState state, RunState.Call call) {
        if (state.phase.equals("PLAN")) {
            return;
        }
        RunState.Task task = state.tasks.get(call.taskId);
        if (task == null || !task.status.equals("RUNNING") || !task.tools.contains(call.name)) {
            throw new IllegalArgumentException("Tool is not permitted for the current task");
        }
        for (String id : task.dependencies) {
            if (!state.tasks.get(id).status.equals("COMPLETED")) {
                throw new IllegalArgumentException("Dependency is not completed: " + id);
            }
        }
    }

    static void observe(RunState state, RunState.Call call, ObjectNode result) {
        RunState.Task task = state.tasks.get(call.taskId);
        if (task == null
                || call.name.equals(SkillCatalog.LOAD)
                || !result.path("ok").asBoolean()
                || result.path("truncated").asBoolean()) {
            return;
        }
        if (call.name.equals("Bash")
                && (result.path("exitCode").asInt(-1) != 0
                        || result.path("timedOut").asBoolean())) {
            return;
        }
        ObjectNode evidence = Json.obj().put("toolCallId", call.id).put("tool", call.name);
        String target = call.arguments.path("path").asText();
        if (call.name.equals("Bash")) {
            target = call.arguments.path("command").asText();
            evidence.put("cwd", call.arguments.path("cwd").asText());
        }
        evidence.put("target", target);
        evidence.set("result", result.deepCopy());
        task.evidence.add(evidence);
    }

    private static boolean satisfied(RunState.Task task) {
        if (task.implicit) {
            return !task.evidence.isEmpty();
        }
        for (JsonNode requirement : task.verification) {
            boolean matched =
                    task.evidence.stream()
                            .anyMatch(
                                    evidence ->
                                            evidence.path("tool").equals(requirement.path("tool"))
                                                    && evidence.path("target")
                                                            .equals(requirement.path("target"))
                                                    && (!evidence.path("tool")
                                                                    .asText()
                                                                    .equals("Bash")
                                                            || evidence.path("cwd")
                                                                    .asText()
                                                                    .equals(".")));
            if (!matched) {
                return false;
            }
        }
        return true;
    }

    static boolean complete(RunState state) {
        return !state.tasks.isEmpty()
                && state.tasks.values().stream().allMatch(task -> task.status.equals("COMPLETED"));
    }

    static String checklist(RunState state) {
        StringBuilder text = new StringBuilder();
        for (RunState.Task task : state.tasks.values()) {
            String marker = " ";
            if (task.status.equals("COMPLETED")) {
                marker = "x";
            }
            text.append("- [")
                    .append(marker)
                    .append("] ")
                    .append(task.id)
                    .append(": ")
                    .append(task.description)
                    .append(" [")
                    .append(task.status)
                    .append("]\n");
        }
        return text.toString();
    }
}
