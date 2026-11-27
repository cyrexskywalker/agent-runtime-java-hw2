package ru.mas.agent;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

class RuntimeTest {
    @TempDir Path temp;
    Path workspace;
    Path policy;
    RunStore store;

    @BeforeEach
    void setup() throws Exception {
        workspace = Files.createDirectories(temp.resolve("workspace"));
        Files.createDirectory(workspace.resolve("private"));
        Files.copy(Path.of("workspace/order.py"), workspace.resolve("order.py"));
        Files.copy(Path.of("workspace/test_order.py"), workspace.resolve("test_order.py"));
        policy = Files.copy(Path.of("policy.json"), temp.resolve("policy.json"));
        store = new RunStore(temp.resolve("state"));
    }

    RunState state(String mode, boolean plan) throws Exception {
        RunState state =
                AgentRuntime.create(
                        workspace, policy, mode, plan, true, "Fix order, don't change tests");
        store.save(state);

        return state;
    }

    AgentRuntime runtime(ModelClient model) {
        return new AgentRuntime(store, model, c -> {});
    }

    ModelClient script(ObjectNode... responses) {
        Deque<ObjectNode> queue = new ArrayDeque<>(List.of(responses));

        return state -> {
            if (queue.isEmpty()) {
                throw new AssertionError("Unexpected model request");
            }

            return queue.removeFirst();
        };
    }

    ObjectNode call(String id, String name, ObjectNode args) {
        return DemoModelClient.functionCall(id, name, args);
    }

    ObjectNode batch(ObjectNode... calls) {
        return DemoModelClient.calls(calls);
    }

    ObjectNode done() {
        return Json.message("assistant", "Done");
    }

    ObjectNode path(String path) {
        return Json.obj().put("path", path);
    }

    ObjectNode write(String value) {
        return path("order.py").put("content", value);
    }

    ObjectNode bash(String command, String cwd) {
        return Json.obj().put("command", command).put("cwd", cwd);
    }

    String original() throws Exception {
        return Files.readString(workspace.resolve("order.py"));
    }

    @Test
    void demoRepairsProjectUsesBashAndPreservesTests() throws Exception {
        byte[] tests = Files.readAllBytes(workspace.resolve("test_order.py"));
        RunState state = state("auto", false);
        runtime(new DemoModelClient()).run(state);

        assertEquals("COMPLETED", state.status);
        assertEquals(DemoModelClient.FIXED, original());
        assertArrayEquals(tests, Files.readAllBytes(workspace.resolve("test_order.py")));
        RunState.Action test =
                state.actions.values().stream()
                        .filter(a -> a.call.name.equals("Bash"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(0, test.result.path("exitCode").asInt(-1));
        assertTrue(test.result.path("stderr").asText().contains("Ran 2 tests"));
        assertFalse(Files.exists(workspace.resolve("__pycache__")));
    }

    @Test
    void safeApprovalsSurviveReloadAndContinueSameBatch() throws Exception {
        RunState state = state("safe", false);
        ModelClient model =
                script(
                        batch(
                                call("r", "read_file", path("order.py")),
                                call("w", "write_file", write(DemoModelClient.FIXED)),
                                call("b", "Bash", bash("python3 -B -m unittest -v", "."))),
                        done());
        runtime(model).run(state);

        assertEquals("WAIT_ACTION", state.status);
        assertEquals("w", state.pendingId);
        state = store.load(state.runId);
        runtime(model).decide(state, "approve", "allow write");

        assertEquals("WAIT_ACTION", state.status);
        assertEquals("b", state.pendingId);
        state = store.load(state.runId);
        runtime(model).decide(state, "approve", "allow tests");

        assertEquals("COMPLETED", state.status);
        assertEquals(2, state.decisions.size());
        assertEquals(1, state.actions.get("w").attempts.size());
    }

    @Test
    void deniedActionBecomesToolResultAndModelCanContinue() throws Exception {
        String before = original();
        RunState state = state("safe", false);
        ModelClient model =
                script(
                        batch(call("w", "write_file", write("bad"))),
                        batch(call("r", "read_file", path("order.py"))),
                        done());
        runtime(model).run(state);
        state = store.load(state.runId);
        runtime(model).decide(state, "reject", "Do not change this file");

        assertEquals(before, original());
        assertEquals("USER_DENIED", state.actions.get("w").result.path("error").asText());
        assertEquals(
                "Do not change this file", state.actions.get("w").result.path("message").asText());
        assertEquals("COMPLETED", state.status);
        assertTrue(state.actions.get("r").result.path("ok").asBoolean());
    }

    @Test
    void autoDeleteStillRequiresApproval() throws Exception {
        Files.writeString(workspace.resolve("scratch.txt"), "x");
        RunState state = state("auto", false);
        ModelClient model = script(batch(call("d", "delete_file", path("scratch.txt"))), done());
        runtime(model).run(state);

        assertEquals("WAIT_ACTION", state.status);
        assertTrue(Files.exists(workspace.resolve("scratch.txt")));
        runtime(model).decide(state, "approve", "delete");

        assertFalse(Files.exists(workspace.resolve("scratch.txt")));
    }

    @Test
    void planBlocksAllSideEffectsAndApprovalDoesNotBypassSafeMode() throws Exception {
        String before = original();
        RunState state = state("safe", true);
        ModelClient model =
                script(
                        batch(
                                call("w0", "write_file", write("bad")),
                                call("b0", "Bash", bash("pwd", ".")),
                                call("d0", "delete_file", path("order.py")),
                                call("r", "read_file", path("order.py")),
                                call("p", "submit_plan", DemoModelClient.examplePlan())),
                        batch(
                                call("r1", "read_file", path("order.py")),
                                call("r2", "read_file", path("test_order.py"))),
                        batch(call("w1", "write_file", write(DemoModelClient.FIXED))),
                        done());
        runtime(model).run(state);

        assertEquals("WAIT_PLAN", state.status);
        assertEquals(before, original());

        for (String id : List.of("w0", "b0", "d0")) {
            assertTrue(state.actions.get(id).attempts.isEmpty());
            assertFalse(state.actions.get(id).result.path("ok").asBoolean());
        }

        state = store.load(state.runId);
        runtime(model).decide(state, "approve", "plan approved");

        assertEquals("EXECUTE", state.phase);
        assertEquals("WAIT_ACTION", state.status);
        assertEquals(before, original());
        runtime(model).decide(state, "approve", "write approved");

        assertEquals(DemoModelClient.FIXED, original());
    }

    @Test
    void rejectedPlanNeverExecutes() throws Exception {
        String before = original();
        RunState state = state("auto", true);
        ModelClient model = script(batch(call("p", "submit_plan", DemoModelClient.examplePlan())));
        runtime(model).run(state);
        runtime(model).decide(state, "reject", "wrong plan");

        assertEquals("PLAN_REJECTED", state.status);
        runtime(model).resume(store.load(state.runId));

        assertEquals(before, original());
    }

    @Test
    void textDuringPlanningCannotStartExecution() throws Exception {
        RunState state = state("auto", true);
        runtime(script(done())).run(state);

        assertEquals("PLAN_INCOMPLETE", state.status);
        assertEquals("PLAN", state.phase);
    }

    @Test
    void completedToolIdIsReplayedWithoutExecutingAgain() throws Exception {
        RunState state = state("auto", false);
        ObjectNode w = call("same", "write_file", write("first"));
        runtime(
                        script(
                                batch(w),
                                batch(call("other", "write_file", write("second"))),
                                batch(w),
                                done()))
                .run(state);
        assertEquals("second", original());
        assertEquals(1, state.actions.get("same").attempts.size());
    }

    @Test
    void changedArgumentsOrNameForSameIdProduceProtocolError() throws Exception {
        RunState state = state("auto", false);
        runtime(
                        script(
                                batch(call("id", "write_file", write("first"))),
                                batch(call("id", "write_file", write("second"))),
                                batch(call("id", "read_file", path("order.py"))),
                                done()))
                .run(state);
        assertEquals("first", original());
        List<JsonNode> messages = new ArrayList<>();
        state.messages.forEach(messages::add);
        long errors =
                messages.stream()
                        .filter(
                                n ->
                                        n.path("role").asText().equals("tool")
                                                && n.path("content")
                                                        .asText()
                                                        .contains("PROTOCOL_ERROR"))
                        .count();
        assertEquals(2, errors);
    }

    static final class SimulatedCrash extends Error {}

    @Test
    void crashAfterWriteRequiresDecisionAndRetryCreatesNewAttempt() throws Exception {
        RunState state = state("auto", false);
        ModelClient model = script(batch(call("w", "write_file", write("changed"))), done());
        AgentRuntime crashing =
                new AgentRuntime(
                        store,
                        model,
                        c -> {
                            throw new SimulatedCrash();
                        });
        assertThrows(SimulatedCrash.class, () -> crashing.run(state));
        assertEquals("changed", original());
        RunState restored = store.load(state.runId);

        assertEquals("STARTED", restored.actions.get("w").status);
        Files.writeString(workspace.resolve("order.py"), "external");
        runtime(model).resume(restored);

        assertEquals("WAIT_RECOVERY", restored.status);
        assertEquals("external", original());
        runtime(model).recover(restored, "retry", "accept");

        assertEquals("changed", original());
        assertEquals(2, restored.actions.get("w").attempts.size());
        assertEquals("UNCERTAIN", restored.actions.get("w").attempts.getFirst().status);
        assertEquals("COMPLETED", restored.status);
    }

    @Test
    void uncertainCallCanBeFailedWithoutReexecution() throws Exception {
        RunState state = state("auto", false);
        ModelClient model = script(batch(call("w", "write_file", write("changed"))), done());

        assertThrows(
                SimulatedCrash.class,
                () ->
                        new AgentRuntime(
                                        store,
                                        model,
                                        c -> {
                                            throw new SimulatedCrash();
                                        })
                                .run(state));
        RunState restored = store.load(state.runId);
        runtime(model).recover(restored, "fail", "accept");

        assertEquals("UNCERTAIN_FAILED", restored.actions.get("w").result.path("error").asText());
        assertEquals(1, restored.actions.get("w").attempts.size());
        assertEquals("changed", original());
    }

    @Test
    void uncertainBashCannotBeRetriedAndCanBeAborted() throws Exception {
        RunState state = state("auto", false);
        ModelClient model = script(batch(call("b", "Bash", bash("pwd", "."))));

        assertThrows(
                SimulatedCrash.class,
                () ->
                        new AgentRuntime(
                                        store,
                                        model,
                                        c -> {
                                            throw new SimulatedCrash();
                                        })
                                .run(state));
        RunState restored = store.load(state.runId);

        assertThrows(
                IllegalArgumentException.class, () -> runtime(model).recover(restored, "retry"));
        runtime(model).recover(restored, "abort");

        assertEquals("FAILED", restored.status);
        runtime(model).resume(store.load(state.runId));
    }

    @Test
    void completedCallsSurviveResumeWhileModelIsUnavailable() throws Exception {
        RunState state = state("auto", false);
        ModelClient model =
                new ModelClient() {

                    int n;

                    public ObjectNode respond(RunState ignored) throws Exception {
                        if (n++ == 0) {
                            return batch(call("w", "write_file", write("changed")));
                        }

                        throw new java.io.IOException("network unavailable");
                    }
                };
        runtime(model).run(state);

        assertEquals("MODEL_ERROR", state.status);
        Files.writeString(workspace.resolve("order.py"), "external");
        state = store.load(state.runId);
        runtime(script(done())).resume(state);

        assertEquals("external", original());
        assertEquals(1, state.actions.get("w").attempts.size());
    }

    @Test
    void policyChangesAreRecheckedAfterApproval() throws Exception {
        String before = original();
        RunState state = state("safe", false);
        ModelClient model = script(batch(call("w", "write_file", write("changed"))), done());
        runtime(model).run(state);
        ObjectNode config = (ObjectNode) Json.MAPPER.readTree(policy.toFile());
        config.withArray("readOnlyFiles").add("order.py");
        Json.MAPPER.writeValue(policy.toFile(), config);
        runtime(model).decide(state, "approve", "yes");

        assertEquals(before, original());
        assertFalse(state.actions.get("w").result.path("ok").asBoolean());
    }

    @Test
    void malformedCallsReturnToolErrorsAndDoNotStopTheBatch() throws Exception {
        RunState state = state("auto", false);
        ObjectNode malformed = call("json", "read_file", path("order.py"));
        ((ObjectNode) malformed.get("function")).put("arguments", "{invalid");
        runtime(
                        script(
                                batch(
                                        malformed,
                                        call("unknown", "network", Json.obj()),
                                        call(
                                                "extra",
                                                "read_file",
                                                path("order.py").put("unexpected", true)),
                                        call("type", "read_file", Json.obj().put("path", 42)),
                                        call("missing", "read_file", Json.obj()),
                                        call("ok", "read_file", path("order.py"))),
                                done()))
                .run(state);
        for (String id : List.of("json", "unknown", "extra", "type", "missing")) {
            assertFalse(state.actions.get(id).result.path("ok").asBoolean());
        }

        assertTrue(state.actions.get("ok").result.path("ok").asBoolean());
        assertEquals("COMPLETED", state.status);

        for (JsonNode msg : state.messages) {
            if (msg.path("role").asText().equals("tool")) {
                assertTrue(msg.hasNonNull("tool_call_id"));
            }
        }
    }

    @Test
    void policyRejectsCommandsDirectoriesTraversalSymlinksAndTestsWrites() throws Exception {
        Policy p = new Policy(workspace, policy);
        p.check("Bash", bash("pwd", "."), "EXECUTE");

        for (String command :
                List.of(
                        "rm -rf .",
                        "pwd; true",
                        "pwd | true",
                        "$(pwd)",
                        "pwd > file",
                        "bash -c pwd",
                        "python3 -c print(1)",
                        "pwd\ntrue")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> p.check("Bash", bash(command, "."), "EXECUTE"));
        }

        assertThrows(
                IllegalArgumentException.class,
                () -> p.check("Bash", bash("pwd", "private"), "EXECUTE"));
        Files.writeString(workspace.resolve("private/secret.txt"), "secret");

        assertThrows(
                IllegalArgumentException.class,
                () -> p.check("read_file", path("private/secret.txt"), "EXECUTE"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        p.check(
                                "write_file",
                                path("private/new.txt").put("content", "x"),
                                "EXECUTE"));
        for (String invalid : List.of("../policy.json", "private/../order.py", policy.toString())) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> p.check("read_file", path(invalid), "EXECUTE"));
        }

        Files.createSymbolicLink(workspace.resolve("escape"), temp);

        assertThrows(
                IllegalArgumentException.class,
                () -> p.check("read_file", path("escape/policy.json"), "EXECUTE"));
        Files.createSymbolicLink(workspace.resolve("internal"), workspace.resolve("order.py"));

        assertThrows(
                IllegalArgumentException.class,
                () -> p.check("read_file", path("internal"), "EXECUTE"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        p.check(
                                "write_file",
                                path("test_order.py").put("content", "bad"),
                                "EXECUTE"));
    }

    @Test
    void denyOverridesAllowAndUnknownActionsAreDenied() throws Exception {
        ObjectNode config = (ObjectNode) Json.MAPPER.readTree(policy.toFile());
        ((ObjectNode) config.get("commands")).withArray("deny").add("pwd");
        ((ObjectNode) config.get("directories")).set("allow", Json.array().add("private"));
        Json.MAPPER.writeValue(policy.toFile(), config);
        Policy p = new Policy(workspace, policy);

        assertThrows(
                IllegalArgumentException.class, () -> p.check("Bash", bash("pwd", "."), "EXECUTE"));
        assertThrows(IllegalArgumentException.class, () -> p.checkPath("private", false));
        assertThrows(IllegalArgumentException.class, () -> p.checkPath("order.py", false));
    }

    @Test
    void maliciousCommandInAllowListIsStillRejected() throws Exception {
        ObjectNode config = (ObjectNode) Json.MAPPER.readTree(policy.toFile());
        ((ObjectNode) config.get("commands")).withArray("allow").add("pwd; true");
        Json.MAPPER.writeValue(policy.toFile(), config);

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Policy(workspace, policy)
                                .check("Bash", bash("pwd; true", "."), "EXECUTE"));
    }

    @Test
    void policyCannotLiveInsideWorkspaceOrAllowOutsideDirectory() throws Exception {
        Path internal = Files.copy(policy, workspace.resolve("policy.json"));

        assertThrows(IllegalArgumentException.class, () -> new Policy(workspace, internal));
        ObjectNode config = (ObjectNode) Json.MAPPER.readTree(policy.toFile());
        ((ObjectNode) config.get("directories")).set("allow", Json.array().add(".."));
        Json.MAPPER.writeValue(policy.toFile(), config);

        assertThrows(IllegalArgumentException.class, () -> new Policy(workspace, policy));
    }

    @Test
    void bashTimeoutOutputLimitAndExitCode() throws Exception {
        ObjectNode timeout = ToolExecutor.bash("sleep 10", workspace, 1, 100);

        assertTrue(timeout.path("timedOut").asBoolean());
        assertFalse(timeout.path("ok").asBoolean());
        ObjectNode output =
                ToolExecutor.bash(
                        "python3 -c 'import sys; print(\"x\"*10000); print(\"y\"*10000,"
                                + " file=sys.stderr)'",
                        workspace,
                        10,
                        100);
        assertTrue(output.path("truncated").asBoolean());
        assertTrue(
                output.path("stdout").asText().length() + output.path("stderr").asText().length()
                        <= 100);
        ObjectNode failed = ToolExecutor.bash("false", workspace, 5, 100);

        assertEquals(1, failed.path("exitCode").asInt());
        assertFalse(failed.path("ok").asBoolean());
    }

    @Test
    void fileReadOutputIsBounded() throws Exception {
        Files.writeString(workspace.resolve("large.txt"), "x".repeat(50000));
        ObjectNode result =
                new ToolExecutor()
                        .execute(
                                new Policy(workspace, policy),
                                "read_file",
                                path("large.txt"),
                                "EXECUTE");
        assertTrue(result.path("truncated").asBoolean());
        assertEquals(32768, result.path("content").asText().length());
    }

    @Test
    void schemaDefinitionsDescribeEveryToolAndValidatePlan() {
        assertEquals(6, Schemas.definitions().size());

        for (JsonNode tool : Schemas.definitions()) {
            JsonNode f = tool.path("function");

            assertTrue(f.has("name"));
            assertTrue(f.has("description"));
            assertEquals("object", f.path("parameters").path("type").asText());
        }

        ObjectNode plan = DemoModelClient.examplePlan();
        plan.set("steps", Json.array());

        assertThrows(IllegalArgumentException.class, () -> Schemas.validate("submit_plan", plan));
    }

    @Test
    void storageLocksAndRunIdValidation() throws Exception {
        RunState state = state("auto", false);
        try (RunStore.Lock ignored = store.lock(state.runId)) {
            assertThrows(
                    java.nio.channels.OverlappingFileLockException.class,
                    () -> store.lock(state.runId));
        }

        assertThrows(IllegalArgumentException.class, () -> store.load("../policy"));
    }

    @Test
    void nonzeroBashResultDoesNotCrashLoop() throws Exception {
        ObjectNode config = (ObjectNode) Json.MAPPER.readTree(policy.toFile());
        ((ObjectNode) config.get("commands")).withArray("allow").add("false");
        ((ObjectNode) config.get("commands")).set("deny", Json.array().add("rm -rf ."));
        Json.MAPPER.writeValue(policy.toFile(), config);
        RunState state = state("auto", false);
        runtime(
                        script(
                                batch(call("failed", "Bash", bash("false", "."))),
                                batch(call("ok", "Bash", bash("pwd", "."))),
                                done()))
                .run(state);
        assertEquals(1, state.actions.get("failed").result.path("exitCode").asInt());
        assertTrue(state.actions.get("ok").result.path("ok").asBoolean());
        assertEquals("COMPLETED", state.status);
    }

    @Test
    void httpAdapterTransmitsSchemasAndMatchingToolResults() throws Exception {
        var server =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());
        List<String> authorizations = Collections.synchronizedList(new ArrayList<>());
        server.createContext(
                "/v1/chat/completions",
                exchange -> {
                    requests.add(
                            Json.parse(
                                    new String(
                                            exchange.getRequestBody().readAllBytes(),
                                            java.nio.charset.StandardCharsets.UTF_8)));
                    authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
                    ObjectNode response;
                    String finishReason;

                    if (requests.size() == 1) {
                        response = batch(call("http-read", "read_file", path("order.py")));
                        finishReason = "tool_calls";
                    } else {
                        response = done();
                        finishReason = "stop";
                    }

                    ObjectNode choice = Json.obj().put("finish_reason", finishReason);
                    choice.set("message", response);
                    ObjectNode body = Json.obj();
                    body.set("choices", Json.array().add(choice));
                    byte[] bytes =
                            body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
        server.start();

        try {
            RunState state = state("auto", false);
            runtime(
                            new HttpModelClient(
                                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/",
                                    "test-model",
                                    "dummy-test-key"))
                    .run(state);
            assertEquals("COMPLETED", state.status);
            assertEquals(2, requests.size());
            assertEquals(6, requests.getFirst().path("tools").size());
            assertEquals("test-model", requests.getFirst().path("model").asText());
            assertEquals("Bearer dummy-test-key", authorizations.getFirst());
            JsonNode messages = requests.getLast().path("messages");
            JsonNode lastMessage = messages.get(messages.size() - 1);

            assertEquals("tool", lastMessage.path("role").asText());
            assertEquals("http-read", lastMessage.path("tool_call_id").asText());
            assertFalse(
                    Files.readString(store.directory.resolve(state.runId + ".json"))
                            .contains("dummy-test-key"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpErrorIsPersistedWithoutLeakingResponseBody() throws Exception {
        var server =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/chat/completions",
                exchange -> {
                    exchange.getRequestBody().readAllBytes();
                    byte[] bytes =
                            "secret-response-data"
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(401, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
        server.start();

        try {
            RunState state = state("auto", false);
            runtime(
                            new HttpModelClient(
                                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                                    "test-model",
                                    "dummy-test-key"))
                    .run(state);
            assertEquals("MODEL_ERROR", state.status);
            assertTrue(state.lastError.contains("401"));
            assertFalse(
                    Files.readString(store.directory.resolve(state.runId + ".json"))
                            .contains("secret-response-data"));
        } finally {
            server.stop(0);
        }
    }
}
