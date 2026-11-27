package ru.mas.agent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.UUID;

final class TrackerCli {
    static boolean run(String[] args) throws Exception {
        switch (args[0]) {
            case "trial" -> trial(args);
            case "session-report" -> sessionReport(args);
            case "chat" -> chat(args);
            case "web" -> TrackerWeb.start(args);
            default -> {
                return false;
            }
        }
        return true;
    }

    private static void sessionReport(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("session-report SESSION_ID");
        }
        String id = UUID.fromString(args[1]).toString();
        Path log = TrackerSession.DATA.resolve(id).resolve("events.jsonl");
        if (!java.nio.file.Files.isRegularFile(log)) {
            throw new IllegalArgumentException("События сессии не найдены");
        }
        var session = new TrackerSession(TrackerSession.DATA, id, null, TrackerSession.settings());
        System.out.println(SessionReport.summarize(session.events(), true).toPrettyString());
    }

    private static void trial(String[] args) throws Exception {
        if (args.length != 7) {
            throw new IllegalArgumentException(
                    "trial STATE_ROOT SESSION_ID WORKSPACE SKILLS A|B REQUEST");
        }
        var settings = TrackerSession.settings();
        settings.put("skillsEnabled", args[5].equals("B"))
                .put("marketCheck", false)
                .put("eval", true);
        settings.set("mcp", Json.obj().put("tracker", true));
        settings.set("disabledSkills", Json.array());
        var session = new TrackerSession(Path.of(args[1]), args[2], Path.of(args[3]), settings);
        if (session.latest() != null) {
            throw new IllegalStateException("Trial already exists");
        }
        show(session.send(args[6], "auto", Path.of(args[4]), new HttpModelClient()));
    }

    private static void chat(String[] args) throws Exception {
        String id = UUID.randomUUID().toString();
        if (args.length == 2) {
            id = args[1];
        } else if (args.length > 2) {
            throw new IllegalArgumentException("chat [SESSION_ID]");
        }
        var settings = TrackerSession.settings();
        var session = new TrackerSession(TrackerSession.DATA, id, null, settings);
        var reader = new BufferedReader(new InputStreamReader(System.in));
        System.out.println(
                "Сессия " + id + ". /stats /doctor /approve /reject /resume /market /exit");
        if (session.latest() != null) {
            show(session.latest());
        }
        printMarket(Market.check(settings, false));
        var model = new HttpModelClient();
        while (true) {
            System.out.print("> ");
            System.out.flush();
            String line = reader.readLine();
            if (line == null || line.equals("/exit")) {
                return;
            }
            try {
                if (line.equals("/stats") || line.equals("/doctor")) {
                    System.out.println(
                            SessionReport.summarize(session.events(), line.equals("/doctor"))
                                    .toPrettyString());
                } else if (line.startsWith("/market")) {
                    System.out.println(Market.command(settings, line).toPrettyString());
                } else if (line.startsWith("/")) {
                    String[] command = line.substring(1).split(" ", 2);
                    String reason = "";
                    if (command.length == 2) {
                        reason = command[1];
                    }
                    show(session.action(command[0], reason, model));
                } else {
                    printMarket(Market.check(settings, false));
                    show(session.send(line, "safe", Path.of("skills"), model));
                }
            } catch (Exception e) {
                System.out.println("Ошибка: " + EventLog.redact(e.getMessage()));
            }
        }
    }

    private static void printMarket(com.fasterxml.jackson.databind.JsonNode report) {
        if (!report.path("news").isEmpty()
                || !report.path("candidates").isEmpty()
                || report.has("error")
                || !report.path("errors").isEmpty()) {
            System.out.println("[market] " + report);
        }
    }

    private static void show(RunState state) {
        System.out.println("run_id: " + state.runId + " | " + state.status);
        if (state.finalAnswer != null) {
            System.out.println(state.finalAnswer);
        }
        if (state.lastError != null) {
            System.out.println(state.lastError);
        }
        if (state.pendingId != null) {
            System.out.println(
                    EventLog.call(state.actions.get(state.pendingId).call).toPrettyString());
        }
    }
}
