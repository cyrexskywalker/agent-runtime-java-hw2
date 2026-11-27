package ru.mas.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.Deque;
import java.util.List;

class AdvancedRuntimeTest {
    @TempDir Path temp;
    Path workspace;
    Path policy;
    RunStore store;
    String original;

    @BeforeEach
    void setup() throws Exception {
        workspace = Files.createDirectories(temp.resolve("workspace"));
        Files.createDirectory(workspace.resolve("private"));
        Files.copy(Path.of("workspace/order.py"), workspace.resolve("order.py"));
        Files.copy(Path.of("workspace/test_order.py"), workspace.resolve("test_order.py"));
        policy = Files.copy(Path.of("policy.json"), temp.resolve("policy.json"));
        store = new RunStore(temp.resolve("state"));
        original = Files.readString(workspace.resolve("order.py"));
    }

    RunState state(boolean plan) throws Exception {
        RunState state = AgentRuntime.create(workspace, policy, "auto", plan, true, "Fix order");
        store.save(state);
        return state;
    }

    AgentRuntime runtime(ModelClient model) {
        return new AgentRuntime(store, model, call -> {});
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

    ObjectNode call(String id, String tool, ObjectNode args) {
        return DemoModelClient.functionCall(id, tool, args);
    }

    ObjectNode write(String id, String path, String content) {
        return call(id, "write_file", Json.obj().put("path", path).put("content", content));
    }

    ObjectNode read(String id, String path) {
        return call(id, "read_file", Json.obj().put("path", path));
    }

    ObjectNode batch(ObjectNode... calls) {
        return DemoModelClient.calls(calls);
    }

    ObjectNode done() {
        return Json.message("assistant", "Done");
    }

    @Test
    void resumedTextPlanStillRequiresStructuredSubmission() throws Exception {
        RunState state = state(true);
        runtime(script(done())).run(state);
        assertEquals("PLAN_INCOMPLETE", state.status);
        RunState restored = store.load(state.runId);
        runtime(
                        current -> {
                            assertTrue(
                                    current.messages
                                            .get(current.messages.size() - 1)
                                            .path("content")
                                            .asText()
                                            .contains("submit_plan"));
                            return batch(
                                    call("plan", "submit_plan", DemoModelClient.examplePlan()));
                        })
                .resume(restored);
        assertEquals("WAIT_PLAN", restored.status);
        assertEquals(3, restored.tasks.size());
        assertEquals(0, restored.spent.sideEffects);
    }

    @Test
    void missingPlanCannotBeApprovedAndBrokenExecutionReturnsToPlanning() throws Exception {
        RunState state = state(true);
        state.status = "WAIT_PLAN";
        state.plan = Json.MAPPER.nullNode();
        assertThrows(
                IllegalArgumentException.class,
                () -> runtime(script()).decide(state, "approve", "approved"));
        state.phase = "EXECUTE";
        state.status = "TASK_INCOMPLETE";
        runtime(script(batch(call("plan", "submit_plan", DemoModelClient.examplePlan()))))
                .resume(state);
        assertEquals("PLAN", state.phase);
        assertEquals("WAIT_PLAN", state.status);
        assertEquals(3, state.tasks.size());
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void textualPermissionRequestResumesWithToolCallAndStillNeedsApproval() throws Exception {
        RunState state = state(false);
        state.mode = "safe";
        runtime(script(done())).run(state);
        assertEquals("TASK_INCOMPLETE", state.status);
        RunState restored = store.load(state.runId);
        runtime(
                        current -> {
                            assertTrue(
                                    current.messages
                                            .get(current.messages.size() - 1)
                                            .path("content")
                                            .asText()
                                            .contains("tool calls"));
                            return batch(write("w", "order.py", "changed"));
                        })
                .resume(restored);
        assertEquals("WAIT_ACTION", restored.status);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void modelRequestLimitIsDurable() throws Exception {
        RunState state = state(false);
        state.limits.modelRequests = 1;
        runtime(script(batch(read("r", "order.py")))).run(state);
        assertEquals("BUDGET_EXHAUSTED", state.status);
        assertEquals(1, state.spent.modelRequests);
        RunState restored = store.load(state.runId);
        runtime(script()).resume(restored);
        assertEquals(1, restored.spent.modelRequests);
        assertEquals(1, restored.spent.toolCalls);
    }

    @Test
    void insufficientToolBudgetRejectsWholeBatch() throws Exception {
        RunState state = state(false);
        state.limits.toolCalls = 1;
        runtime(script(batch(write("a", "order.py", "changed"), write("b", "new.txt", "new"))))
                .run(state);
        assertEquals("BUDGET_EXHAUSTED", state.status);
        assertTrue(state.actions.isEmpty());
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
        assertFalse(Files.exists(workspace.resolve("new.txt")));
        assertEquals(0, state.spent.toolCalls);
    }

    @Test
    void insufficientEffectBudgetRejectsWholeBatch() throws Exception {
        RunState state = state(false);
        state.limits.sideEffects = 1;
        runtime(script(batch(write("a", "order.py", "changed"), write("b", "new.txt", "new"))))
                .run(state);
        assertEquals("BUDGET_EXHAUSTED", state.status);
        assertTrue(state.actions.isEmpty());
        assertEquals(0, state.spent.sideEffects);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void resultBudgetRejectsWholeBatchWhenMinimumCannotFit() throws Exception {
        RunState state = state(false);
        state.limits.resultBytes = 63;
        runtime(script(batch(read("a", "order.py"), read("b", "test_order.py")))).run(state);
        assertEquals("BUDGET_EXHAUSTED", state.status);
        assertTrue(state.actions.isEmpty());
        assertEquals(0, state.spent.resultBytes);
    }

    @Test
    void outputsAreTruncatedWithinSharedUtf8Budget() throws Exception {
        Files.writeString(workspace.resolve("large.txt"), "Привет🌍".repeat(1000));
        RunState state = state(false);
        state.limits.resultBytes = 80;
        runtime(script(batch(read("a", "large.txt"), read("b", "large.txt")), done())).run(state);
        long size = 0;
        for (JsonNode message : state.messages) {
            if (message.path("role").asText().equals("tool")) {
                JsonNode result = Json.parse(message.path("content").asText());
                size += Budget.bytes(result);
                assertTrue(result.path("truncated").asBoolean());
            }
        }
        assertEquals(size, state.spent.resultBytes);
        assertTrue(size <= 80);
        assertEquals(2, state.actions.size());
    }

    @Test
    void exhaustedOutputBudgetPreventsSideEffect() throws Exception {
        RunState state = state(false);
        state.limits.resultBytes = 0;
        runtime(script(batch(write("w", "order.py", "changed")))).run(state);
        assertEquals("BUDGET_EXHAUSTED", state.status);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    static final class Crash extends Error {}

    @Test
    void crashAfterReservationDoesNotRefundBudgetOrExecuteAutomatically() throws Exception {
        RunState state = state(false);
        ModelClient model = script(batch(write("w", "order.py", "changed")), done());
        AgentRuntime.FailurePoint failure =
                new AgentRuntime.FailurePoint() {
                    @Override
                    public void beforeExecution(RunState.Call call) {
                        throw new Crash();
                    }

                    @Override
                    public void afterExecution(RunState.Call call) {}
                };
        assertThrows(Crash.class, () -> new AgentRuntime(store, model, failure).run(state));
        RunState restored = store.load(state.runId);
        long reserved = restored.spent.resultBytes;
        assertTrue(reserved > 0);
        assertEquals(1, restored.spent.toolCalls);
        assertEquals(1, restored.spent.sideEffects);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
        runtime(model).resume(restored);
        assertEquals("WAIT_RECOVERY", restored.status);
        assertEquals(reserved, restored.spent.resultBytes);
        runtime(model).recover(restored, "retry");
        assertEquals(2, restored.spent.toolCalls);
        assertEquals(2, restored.spent.sideEffects);
        assertTrue(restored.spent.resultBytes > reserved);
        assertEquals(2, restored.actions.get("w").attempts.size());
    }

    @Test
    void planAndResumeShareBudgetAndTasksHavePersistedEvidence() throws Exception {
        RunState state = state(true);
        byte[] tests = Files.readAllBytes(workspace.resolve("test_order.py"));
        runtime(new DemoModelClient()).run(state);
        assertEquals("WAIT_PLAN", state.status);
        long planningRequests = state.spent.modelRequests;
        long planningCalls = state.spent.toolCalls;
        assertEquals(0, state.spent.sideEffects);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
        assertTrue(state.actions.values().stream().allMatch(action -> action.call.taskId == null));
        assertEquals(List.copyOf(state.actions.keySet()), state.planningCallIds);
        RunState restored = store.load(state.runId);
        runtime(new DemoModelClient()).decide(restored, "approve", "approved");
        assertEquals("COMPLETED", restored.status);
        assertEquals(3, restored.tasks.size());
        assertEquals(state.planningCallIds, restored.planningCallIds);
        assertTrue(restored.spent.modelRequests > planningRequests);
        assertTrue(restored.spent.toolCalls > planningCalls);
        assertEquals(List.of("inspect"), restored.tasks.get("fix").dependencies);
        assertEquals(List.of("fix"), restored.tasks.get("test").dependencies);
        for (RunState.Task task : restored.tasks.values()) {
            assertEquals("COMPLETED", task.status);
            assertFalse(task.evidence.isEmpty());
            assertFalse(task.callIds.isEmpty());
            for (String callId : task.callIds) {
                assertFalse(restored.planningCallIds.contains(callId));
                assertEquals(task.id, restored.actions.get(callId).call.taskId);
            }
        }
        assertTrue(TaskScheduler.checklist(restored).contains("- [x] test:"));
        long completedCalls = restored.spent.toolCalls;
        RunState completed = store.load(state.runId);
        runtime(script()).resume(completed);
        assertEquals(completedCalls, completed.spent.toolCalls);
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                tests, Files.readAllBytes(workspace.resolve("test_order.py")));
        assertTrue(ChangeJournal.diff(completed).contains("+    return sum(prices) *"));
        ChangeJournal.rollback(completed, store);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void prematureTextDoesNotCompleteTasks() throws Exception {
        RunState state = state(true);
        ModelClient model =
                script(batch(call("p", "submit_plan", DemoModelClient.examplePlan())), done());
        runtime(model).run(state);
        runtime(model).decide(state, "approve", "yes");
        assertEquals("TASK_INCOMPLETE", state.status);
        assertEquals("RUNNING", state.tasks.get("inspect").status);
        assertEquals("PENDING", state.tasks.get("fix").status);
        assertEquals("PENDING", state.tasks.get("test").status);
    }

    @Test
    void dependencyPreventsWritingBeforeInspection() throws Exception {
        RunState state = state(true);
        ModelClient model =
                script(
                        batch(call("p", "submit_plan", DemoModelClient.examplePlan())),
                        batch(write("w", "order.py", "changed")),
                        done());
        runtime(model).run(state);
        runtime(model).decide(state, "approve", "yes");
        assertFalse(state.actions.get("w").result.path("ok").asBoolean());
        assertTrue(state.actions.get("w").attempts.isEmpty());
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void cyclicUnknownAndDuplicateTaskIdsAreRejected() {
        ObjectNode cyclic = DemoModelClient.examplePlan();
        ((ObjectNode) cyclic.path("steps").get(0)).set("dependencies", Json.array().add("test"));
        assertThrows(IllegalArgumentException.class, () -> Schemas.validate("submit_plan", cyclic));
        ObjectNode unknown = DemoModelClient.examplePlan();
        ((ObjectNode) unknown.path("steps").get(1))
                .set("dependencies", Json.array().add("missing"));
        assertThrows(
                IllegalArgumentException.class, () -> Schemas.validate("submit_plan", unknown));
        ObjectNode duplicate = DemoModelClient.examplePlan();
        ((ObjectNode) duplicate.path("steps").get(1)).put("id", "inspect");
        assertThrows(
                IllegalArgumentException.class, () -> Schemas.validate("submit_plan", duplicate));
    }

    @Test
    void externalTreeChangesStopActionBeforeWriting() throws Exception {
        RunState state = state(false);
        Files.writeString(workspace.resolve("outside.txt"), "external");
        runtime(script(batch(write("w", "order.py", "changed")))).run(state);
        assertEquals("CONFLICT", state.status);
        assertTrue(state.actions.get("w").attempts.isEmpty());
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
        Files.delete(workspace.resolve("outside.txt"));
        RunState restored = store.load(state.runId);
        runtime(script(done())).resume(restored);
        assertEquals("changed", Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void journalHandlesCreateModifyDeleteAndRestoresAfterReload() throws Exception {
        Files.writeString(workspace.resolve("removed.txt"), "original removed");
        RunState state = state(false);
        ModelClient model =
                script(
                        batch(
                                write("w1", "order.py", "first"),
                                write("w2", "order.py", "last"),
                                write("new", "new.txt", "new"),
                                call(
                                        "delete",
                                        "delete_file",
                                        Json.obj().put("path", "removed.txt"))),
                        done());
        runtime(model).run(state);
        assertEquals("WAIT_ACTION", state.status);
        runtime(model).decide(state, "approve", "delete");
        assertEquals(3, state.journal.originals.size());
        assertNull(state.journal.originals.get("new.txt"));
        assertNull(state.journal.latest.get("removed.txt"));
        assertNotNull(state.journal.originals.get("order.py").sha256);
        String diff = ChangeJournal.diff(state);
        assertTrue(diff.contains("+last"));
        assertTrue(diff.contains("-original removed"));
        assertTrue(diff.contains("+new"));
        Files.writeString(workspace.resolve("unrelated.txt"), "keep");
        RunState restored = store.load(state.runId);
        ChangeJournal.rollback(restored, store);
        assertEquals("ROLLED_BACK", store.load(state.runId).status);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
        assertEquals("original removed", Files.readString(workspace.resolve("removed.txt")));
        assertFalse(Files.exists(workspace.resolve("new.txt")));
        assertEquals("keep", Files.readString(workspace.resolve("unrelated.txt")));
    }

    @Test
    void rollbackConflictDoesNotOverwriteAnyFile() throws Exception {
        RunState state = state(false);
        runtime(
                        script(
                                batch(
                                        write("a", "order.py", "agent"),
                                        write("b", "new.txt", "new")),
                                done()))
                .run(state);
        Files.writeString(workspace.resolve("new.txt"), "external");
        assertThrows(
                ChangeJournal.Conflict.class,
                () -> ChangeJournal.rollback(store.load(state.runId), store));
        assertEquals("agent", Files.readString(workspace.resolve("order.py")));
        assertEquals("external", Files.readString(workspace.resolve("new.txt")));
    }

    @Test
    void rollbackRechecksPolicyAndSymlinks() throws Exception {
        RunState state = state(false);
        runtime(script(batch(write("w", "order.py", "agent")), done())).run(state);
        ObjectNode config = (ObjectNode) Json.MAPPER.readTree(policy.toFile());
        config.withArray("readOnlyFiles").add("order.py");
        Json.MAPPER.writeValue(policy.toFile(), config);
        assertThrows(IllegalArgumentException.class, () -> ChangeJournal.rollback(state, store));
        assertEquals("agent", Files.readString(workspace.resolve("order.py")));
        Files.copy(
                Path.of("policy.json"), policy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Path external = temp.resolve("external.txt");
        Files.writeString(external, "outside");
        Files.delete(workspace.resolve("order.py"));
        Files.createSymbolicLink(workspace.resolve("order.py"), external);
        assertThrows(IllegalArgumentException.class, () -> ChangeJournal.rollback(state, store));
        assertEquals("outside", Files.readString(external));
    }

    @Test
    void bashFileChangesAreJournaledEvenWhenTestsFail() throws Exception {
        Files.writeString(
                workspace.resolve("test_mutation.py"),
                """
                from pathlib import Path
                Path('generated.txt').write_text('created by tests')
                Path('order.py').write_text('# modified by tests')
                """);
        RunState state = state(false);
        runtime(
                        script(
                                batch(
                                        call(
                                                "b",
                                                "Bash",
                                                Json.obj()
                                                        .put("command", "python3 -B -m unittest -v")
                                                        .put("cwd", "."))),
                                done()))
                .run(state);
        assertTrue(state.journal.originals.containsKey("generated.txt"));
        assertTrue(state.journal.originals.containsKey("order.py"));
        assertNotNull(state.actions.get("b").attempts.getFirst().beforeTree);
        assertNotNull(state.actions.get("b").attempts.getFirst().afterTree);
        ChangeJournal.rollback(store.load(state.runId), store);
        assertFalse(Files.exists(workspace.resolve("generated.txt")));
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void uncertainChangesNeedExplicitAttributionBeforeRollback() throws Exception {
        RunState state = state(false);
        ModelClient model = script(batch(write("w", "order.py", "agent")));
        assertThrows(
                Crash.class,
                () ->
                        new AgentRuntime(
                                        store,
                                        model,
                                        call -> {
                                            throw new Crash();
                                        })
                                .run(state));
        RunState restored = store.load(state.runId);
        runtime(model).resume(restored);
        assertEquals("WAIT_RECOVERY", restored.status);
        assertTrue(
                ChangeJournal.uncertainDiff(restored, new Policy(workspace, policy))
                        .contains("+agent"));
        assertThrows(IllegalStateException.class, () -> ChangeJournal.rollback(restored, store));
        assertThrows(
                IllegalArgumentException.class, () -> runtime(model).recover(restored, "abort"));
        runtime(model).recover(restored, "abort", "accept");
        assertEquals("FAILED", restored.status);
        ChangeJournal.rollback(store.load(state.runId), store);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void rejectedAttributionDoesNotMakeExternalChangesRollbackable() throws Exception {
        RunState state = state(false);
        ModelClient model = script(batch(write("w", "order.py", "changed")));
        assertThrows(
                Crash.class,
                () ->
                        new AgentRuntime(
                                        store,
                                        model,
                                        call -> {
                                            throw new Crash();
                                        })
                                .run(state));
        RunState restored = store.load(state.runId);
        runtime(model).recover(restored, "abort", "reject");
        assertTrue(restored.journal.originals.isEmpty());
        ChangeJournal.rollback(restored, store);
        assertEquals("changed", Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void retryCannotResetExhaustedEffectBudget() throws Exception {
        RunState state = state(false);
        state.limits.sideEffects = 1;
        ModelClient model = script(batch(write("w", "order.py", "changed")));
        assertThrows(
                Crash.class,
                () ->
                        new AgentRuntime(
                                        store,
                                        model,
                                        call -> {
                                            throw new Crash();
                                        })
                                .run(state));
        RunState restored = store.load(state.runId);
        runtime(model).recover(restored, "retry", "accept");
        assertEquals("WAIT_RECOVERY", restored.status);
        assertEquals(1, restored.actions.get("w").attempts.size());
        assertEquals(1, restored.spent.sideEffects);
        runtime(model).recover(restored, "abort", "accept");
        ChangeJournal.rollback(restored, store);
        assertEquals(original, Files.readString(workspace.resolve("order.py")));
    }

    @Test
    void resumeInMiddleOfPlanDoesNotRepeatCompletedTask() throws Exception {
        RunState state = state(true);
        state.mode = "safe";
        runtime(new DemoModelClient()).run(state);
        runtime(new DemoModelClient()).decide(state, "approve", "plan");
        assertEquals("WAIT_ACTION", state.status);
        assertEquals("COMPLETED", state.tasks.get("inspect").status);
        assertEquals("fix", state.currentTaskId);
        long readCount =
                state.actions.values().stream()
                        .filter(action -> "inspect".equals(action.call.taskId))
                        .count();
        RunState restored = store.load(state.runId);
        runtime(new DemoModelClient()).decide(restored, "approve", "write");
        assertEquals("WAIT_ACTION", restored.status);
        assertEquals("test", restored.currentTaskId);
        restored = store.load(state.runId);
        runtime(new DemoModelClient()).decide(restored, "approve", "tests");
        assertEquals("COMPLETED", restored.status);
        assertEquals(
                readCount,
                restored.actions.values().stream()
                        .filter(action -> "inspect".equals(action.call.taskId))
                        .count());
    }

    @Test
    void interruptedRollbackCanFinishWithoutTouchingUnrelatedFiles() throws Exception {
        RunState state = state(false);
        runtime(
                        script(
                                batch(
                                        write("a", "order.py", "agent"),
                                        write("b", "new.txt", "new")),
                                done()))
                .run(state);
        state.status = "ROLLING_BACK";
        state.journal.rollbackStatus = "STARTED";
        store.save(state);
        Files.writeString(workspace.resolve("order.py"), original);
        Files.writeString(workspace.resolve("unrelated.txt"), "keep");
        RunState restored = store.load(state.runId);
        ChangeJournal.rollback(restored, store);
        assertEquals("ROLLED_BACK", restored.status);
        assertFalse(Files.exists(workspace.resolve("new.txt")));
        assertEquals("keep", Files.readString(workspace.resolve("unrelated.txt")));
    }

    @Test
    void workspaceReplacementBySymlinkIsRejected() throws Exception {
        RunState state = state(false);
        Path moved = temp.resolve("moved");
        Files.move(workspace, moved);
        Files.createSymbolicLink(workspace, moved);
        runtime(script(batch(write("w", "order.py", "changed")), done())).run(state);
        assertEquals(original, Files.readString(moved.resolve("order.py")));
        assertFalse(state.actions.get("w").result.path("ok").asBoolean());
    }

    @Test
    void bashInAnotherDirectoryCannotSatisfyRootVerification() throws Exception {
        Files.createDirectory(workspace.resolve("empty"));
        RunState state = state(true);
        ObjectNode plan = DemoModelClient.examplePlan();
        ObjectNode step = Json.obj().put("id", "check").put("description", "Check root");
        step.set("dependencies", Json.array());
        step.set("tools", Json.array().add("Bash"));
        step.set(
                "verification",
                Json.array().add(Json.obj().put("tool", "Bash").put("target", "pwd")));
        plan.set("steps", Json.array().add(step));
        ModelClient model =
                script(
                        batch(call("p", "submit_plan", plan)),
                        batch(
                                call(
                                        "b",
                                        "Bash",
                                        Json.obj().put("command", "pwd").put("cwd", "empty"))),
                        done());
        runtime(model).run(state);
        runtime(model).decide(state, "approve", "plan");
        assertEquals("TASK_INCOMPLETE", state.status);
        assertEquals("RUNNING", state.tasks.get("check").status);
    }

    @Test
    void legacyStateCanBeReadButCannotResetItsBudgetByResuming() throws Exception {
        RunState state = state(false);
        state.version = 1;
        store.save(state);
        RunState legacy = store.load(state.runId);
        assertEquals(1, legacy.version);
        assertThrows(IllegalStateException.class, () -> runtime(script()).resume(legacy));
        assertThrows(IllegalStateException.class, () -> ChangeJournal.rollback(legacy, store));
    }
}
