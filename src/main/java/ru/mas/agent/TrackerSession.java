package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class TrackerSession {
    static final Path DATA = Path.of(".tracker").toAbsolutePath();
    final RunStore store;
    final String id;
    private final Path workspace;
    private final ObjectNode settings;

    TrackerSession(Path root, String id, Path workspace, ObjectNode settings) throws IOException {
        this.id = UUID.fromString(id).toString();
        store = new RunStore(root.resolve(this.id));
        if (workspace == null) {
            this.workspace = store.directory.resolve("workspace");
            Files.createDirectories(this.workspace);
            Path fixture = this.workspace.resolve("course.txt");
            if (!Files.exists(fixture)) {
                Files.copy(Path.of("tracker/course.txt"), fixture);
            }
        } else {
            this.workspace = workspace;
        }
        this.settings = settings;
    }

    static synchronized ObjectNode settings() throws IOException {
        Path path = DATA.resolve("settings.json");
        if (Files.exists(path)) {
            JsonNode value = Json.MAPPER.readTree(path.toFile());
            if (value.isObject()) {
                return (ObjectNode) value;
            }
            throw new IOException("Tracker settings must be a JSON object");
        }
        ObjectNode result =
                Json.obj()
                        .put("skillsEnabled", true)
                        .put("marketCheck", true)
                        .put("autoUpdate", false)
                        .put("marketVersion", "v1");
        result.set("mcp", Json.obj().put("tracker", true));
        result.set("disabledSkills", Json.array());
        return result;
    }

    static synchronized void saveSettings(ObjectNode settings) throws IOException {
        Files.createDirectories(DATA);
        Path temp = Files.createTempFile(DATA, "settings-", ".tmp");
        Files.writeString(temp, settings.toPrettyString());
        Files.move(
                temp,
                DATA.resolve("settings.json"),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    List<JsonNode> events() throws IOException {
        Path path = store.directory.resolve("events.jsonl");
        if (!Files.exists(path)) {
            return List.of();
        }
        String content = Files.readString(path);
        int end = content.lastIndexOf('\n');
        var events = new java.util.ArrayList<JsonNode>();
        if (end >= 0) {
            for (String line : content.substring(0, end).split("\n")) {
                events.add(Json.parse(line));
            }
        }
        return events;
    }

    RunState latest() throws IOException {
        String latest = null;
        for (JsonNode event : events()) {
            if (event.path("type").asText().equals("run_start")) {
                latest = event.path("run_id").asText();
            }
        }
        if (latest == null) {
            return null;
        }
        return store.load(latest);
    }

    synchronized RunState send(String issue, String mode, Path skills, ModelClient model)
            throws Exception {
        try (var sessionLock = store.lock(id)) {
            return sendLocked(issue, mode, skills, model);
        }
    }

    private RunState sendLocked(String issue, String mode, Path skills, ModelClient model)
            throws Exception {
        String request = EventLog.redact(issue.strip());
        if (request.isEmpty() || request.length() > 12000) {
            throw new IllegalArgumentException("Введите запрос длиной от 1 до 12000 символов");
        }
        RunState previous = latest();
        if (previous != null
                && Set.of("WAIT_ACTION", "WAIT_RECOVERY", "RUNNING").contains(previous.status)) {
            throw new IllegalStateException("Сначала завершите ожидающий запуск");
        }
        RunState state =
                AgentRuntime.create(
                        workspace, Path.of("tracker-policy.json"), mode, false, false, request);
        state.sessionId = id;
        state.userRequest = request;
        state.limits = Budget.limits(Path.of("tracker-budget.json"));
        state.messages.removeAll();
        state.messages.add(
                Json.message(
                        "system",
                        """
You help with a local course tracker. Use actual tool results, never invent source data.
If input is ambiguous, ask a specific question. If the source fails, say so.
To perform a tool action, send a tool call. Runtime handles approval, never ask for
approval in text. Use relative workspace paths; follow local policy.
Skills are optional procedures and do not grant permissions.
Finish with a short truthful answer in the user's language.
"""));
        for (JsonNode event : events()) {
            String type = event.path("type").asText();
            JsonNode data = event.path("data");
            if (type.equals("run_start")) {
                state.messages.add(Json.message("user", data.path("request").asText()));
            } else if (type.equals("run_end") && data.hasNonNull("answer")) {
                state.messages.add(Json.message("assistant", data.path("answer").asText()));
            }
        }
        state.messages.add(Json.message("user", request));
        if (settings.path("mcp").isObject()) {
            state.mcpConfig = (ObjectNode) settings.path("mcp").deepCopy();
        }
        store.save(state);
        EventLog.add(store.directory, state, "run_start", Json.obj().put("request", request));
        if (settings.path("skillsEnabled").asBoolean(true)) {
            Set<String> disabled = new HashSet<>();
            settings.path("disabledSkills").forEach(item -> disabled.add(item.asText()));
            if (settings.path("eval").asBoolean()) {
                SkillCatalog.discover(skills, disabled, state, store.directory);
            } else {
                ObjectNode installed = Market.active();
                Set<String> bundledSkip = new HashSet<>(disabled);
                installed.properties().stream()
                        .filter(item -> item.getValue().has("active"))
                        .forEach(item -> bundledSkip.add(item.getKey()));
                SkillCatalog.discover(skills, bundledSkip, state, store.directory);
                SkillCatalog.installed(installed, disabled, state, store.directory);
                if (settings.path("marketCheck").asBoolean()) {
                    state.marketConfig = settings.deepCopy();
                    state.extraTools.add(
                            Schemas.definition(
                                    Market.SEARCH,
                                    "Find optional uninstalled skills by keyword.",
                                    Schemas.object("query", Schemas.string())));
                    state.extraTools.add(
                            Schemas.definition(
                                    Market.INSTALL,
                                    "Request installation of one skill from the approved local"
                                        + " catalog. User confirmation required. It can be loaded"
                                        + " in the next run.",
                                    Schemas.object("name", Schemas.string())));
                }
            }
        }
        McpClient.discover(state, store.directory);
        state.extraTools.forEach(
                wrapper ->
                        state.tasks
                                .get("execute")
                                .tools
                                .add(wrapper.path("function").path("name").asText()));
        store.save(state);
        return drive(state, "start", "", model);
    }

    synchronized RunState action(String choice, String reason, ModelClient model) throws Exception {
        try (var sessionLock = store.lock(id)) {
            RunState state = latest();
            if (state == null) {
                throw new IllegalStateException("Нет запуска");
            }
            return drive(state, choice, EventLog.redact(reason), model);
        }
    }

    private RunState drive(RunState state, String action, String reason, ModelClient model)
            throws Exception {
        try (var lock = store.lock(state.runId)) {
            state = store.load(state.runId);
            AgentRuntime runtime = new AgentRuntime(store, model, call -> {});
            switch (action) {
                case "start" -> runtime.run(state);
                case "resume" -> runtime.resume(state);
                case "approve", "reject" -> runtime.decide(state, action, reason);
                case "abort" -> {
                    runtime.detectUncertain(state);
                    runtime.recover(state, "abort", reason);
                }
                default -> throw new IllegalArgumentException("Неизвестное действие");
            }
            String event = "run_end";
            if (Set.of("WAIT_ACTION", "WAIT_PLAN", "WAIT_RECOVERY").contains(state.status)) {
                event = "run_wait";
            }
            ObjectNode data =
                    Json.obj()
                            .put("status", state.status)
                            .put("answer", state.finalAnswer)
                            .put("error", state.lastError);
            if (state.pendingId != null) {
                data.set("pending", EventLog.call(state.actions.get(state.pendingId).call));
            }
            EventLog.add(store.directory, state, event, data);
            return state;
        }
    }
}
