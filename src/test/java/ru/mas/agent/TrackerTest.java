package ru.mas.agent;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

class TrackerTest {
    @TempDir Path temp;

    @Test
    void sessionLoadsOnlyChosenSkillCallsMcpAndContinuesAfterConfirmation() throws Exception {
        var settings = Json.obj().put("skillsEnabled", true).put("eval", true);
        settings.set("mcp", Json.obj().put("tracker", true));
        Path skills = Files.createDirectory(temp.resolve("skills"));
        Path malformed = Files.createDirectory(skills.resolve("broken"));
        Files.writeString(malformed.resolve("SKILL.md"), "no YAML");
        Path valid = Files.createDirectory(skills.resolve("open-task-export"));
        Files.copy(Path.of("skills/open-task-export/SKILL.md"), valid.resolve("SKILL.md"));
        String id = UUID.randomUUID().toString();
        var session = new TrackerSession(temp, id, null, settings);
        RunState started =
                session.send(
                        "Export the tasks",
                        "safe",
                        skills,
                        state -> {
                            return switch (state.actions.size()) {
                                case 0 -> {
                                    assertFalse(
                                            state.messages.toString().contains("убери дубликаты"));
                                    assertTrue(
                                            state.messages.toString().contains("open-task-export"));
                                    yield DemoModelClient.calls(
                                            DemoModelClient.functionCall(
                                                    "skill",
                                                    "load_skill",
                                                    Json.obj().put("name", "open-task-export")));
                                }
                                case 1 -> {
                                    assertTrue(
                                            state.messages.toString().contains("убери дубликаты"),
                                            () -> state.actions.get("skill").result.toString());
                                    yield DemoModelClient.calls(
                                            DemoModelClient.functionCall(
                                                    "read",
                                                    "mcp__tracker__list_tasks",
                                                    Json.obj()));
                                }
                                default ->
                                        DemoModelClient.calls(
                                                DemoModelClient.functionCall(
                                                        "write",
                                                        "write_file",
                                                        Json.obj()
                                                                .put("path", "tasks.json")
                                                                .put(
                                                                        "content",
                                                                        "[\"T1\",\"T3\",\"T4\"]")));
                            };
                        });
        assertEquals("WAIT_ACTION", started.status);
        assertFalse(Files.exists(Path.of(started.workspace).resolve("tasks.json")));
        assertTrue(started.actions.get("read").result.path("mcp").toString().contains("T4"));
        var reopened = new TrackerSession(temp, id, null, settings);
        RunState finished =
                reopened.action(
                        "approve", "", state -> Json.message("assistant", "Exported three tasks."));
        assertEquals("COMPLETED", finished.status);
        assertTrue(Files.isRegularFile(Path.of(finished.workspace).resolve("tasks.json")));
        RunState next =
                reopened.send(
                        "How many?",
                        "safe",
                        skills,
                        state -> {
                            assertTrue(state.messages.toString().contains("Exported three tasks."));
                            return Json.message("assistant", "Three.");
                        });
        assertNotEquals(finished.runId, next.runId);
        var stats = SessionReport.summarize(reopened.events(), false);
        assertEquals(1, stats.path("skill_activations").path("open-task-export").asInt());
        assertEquals(1, stats.path("mcp_calls").path("tracker/list_tasks").asInt());
        assertEquals("unknown", stats.path("input_tokens").path("status").asText());
        assertTrue(
                reopened.events().stream()
                        .anyMatch(e -> e.path("type").asText().equals("skill_error")));
    }

    @Test
    void mcpOutageAndDenyAreLoggedAndDoctorDistinguishesRepeatedErrors() throws Exception {
        var settings = Json.obj().put("skillsEnabled", false);
        settings.set("mcp", Json.obj().put("tracker", true));
        var session = new TrackerSession(temp, UUID.randomUUID().toString(), null, settings);
        RunState state =
                session.send(
                        "Read tasks",
                        "safe",
                        Path.of("skills"),
                        current -> {
                            if (current.actions.isEmpty()) {
                                assertFalse(
                                        current.extraTools.toString().contains("restricted_tasks"));
                                return DemoModelClient.calls(
                                        DemoModelClient.functionCall(
                                                "outage",
                                                "mcp__tracker__unavailable_tasks",
                                                Json.obj()),
                                        DemoModelClient.functionCall(
                                                "denied1",
                                                "mcp__tracker__restricted_tasks",
                                                Json.obj()),
                                        DemoModelClient.functionCall(
                                                "denied2",
                                                "mcp__tracker__restricted_tasks",
                                                Json.obj()));
                            }
                            return Json.message("assistant", "Source unavailable");
                        });
        assertEquals(
                "MCP_TOOL_ERROR",
                state.actions.get("outage").result.path("error").asText(),
                () -> state.actions.get("outage").result.toString());
        assertEquals(
                "VALIDATION_OR_POLICY", state.actions.get("denied1").result.path("error").asText());
        var normal =
                SessionReport.summarize(
                        session.events().stream()
                                .filter(
                                        e ->
                                                !e.path("data")
                                                        .path("tool_call_id")
                                                        .asText()
                                                        .equals("denied2"))
                                .toList(),
                        true);
        assertEquals(0, normal.path("findings").size());
        var doctor = SessionReport.summarize(session.events(), true);
        assertEquals(1, doctor.path("findings").size());
        assertEquals("repeated_error", doctor.path("findings").get(0).path("type").asText());
        assertEquals(2, doctor.path("findings").get(0).path("event_ids").size());
    }

    @Test
    void doctorDistinguishesRepeatedReadsFromChangedContent() {
        var first = readEvent("read-1", "old");
        var unchanged = readEvent("read-2", "old");
        var changed = readEvent("read-3", "new");

        var findings =
                SessionReport.summarize(java.util.List.of(first, unchanged), true).path("findings");
        assertEquals(1, findings.size());
        assertEquals("same_content_read", findings.get(0).path("type").asText());
        assertEquals(2, findings.get(0).path("count").asInt());
        assertTrue(
                SessionReport.summarize(java.util.List.of(first, changed), true)
                        .path("findings")
                        .isEmpty());
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode readEvent(
            String id, String text) {
        var event = Json.obj().put("id", id).put("run_id", "r1").put("type", "tool_result");
        var data = event.putObject("data").put("name", "read_file");
        data.putObject("arguments").put("path", "course.txt");
        data.putObject("result").put("ok", true).put("content", text);
        return event;
    }
}
