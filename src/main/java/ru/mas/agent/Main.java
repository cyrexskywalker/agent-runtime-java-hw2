package ru.mas.agent;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public final class Main {
    public static void main(String[] args) {
        try {
            execute(args);
        } catch (Exception e) {
            System.err.println("Ошибка: " + EventLog.redact(e.getMessage()));
            System.exit(1);
        }
    }

    private static void execute(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
            help();
            return;
        }

        if (TrackerCli.run(args)) {
            return;
        }
        String command = args[0];

        if (!Set.of(
                        "start",
                        "resume",
                        "status",
                        "approve",
                        "reject",
                        "recover",
                        "tasks",
                        "diff",
                        "rollback")
                .contains(command)) {
            throw new IllegalArgumentException("Unknown command: " + command);
        }

        Map<String, String> options = options(args);
        RunStore store = new RunStore(Path.of(options.getOrDefault("state-dir", ".agent")));
        RunState state;

        if (command.equals("start")) {
            state =
                    AgentRuntime.create(
                            Path.of(options.getOrDefault("workspace", "workspace")),
                            Path.of(options.getOrDefault("policy", "policy.json")),
                            options.getOrDefault("mode", "safe"),
                            options.containsKey("plan"),
                            options.containsKey("demo"),
                            required(options, "task"));
            state.limits = Budget.limits(Path.of(options.getOrDefault("budget", "budget.json")));
            if (store.directory.startsWith(Path.of(state.workspace))) {
                throw new IllegalArgumentException("State directory must be outside workspace");
            }
        } else {
            state = store.load(required(options, "run"));
        }

        try (RunStore.Lock ignored = store.lock(state.runId)) {
            if (!command.equals("start")) {
                state = store.load(state.runId);
            }

            ModelClient model;

            if (state.modelKind.equals("demo")) {
                model = new DemoModelClient();
            } else {
                model = new HttpModelClient();
            }

            AgentRuntime runtime =
                    new AgentRuntime(
                            store,
                            model,
                            call -> {
                                if (call.name.equals(System.getenv("AGENT_FAIL_AFTER_TOOL"))) {
                                    System.err.println(
                                            "Simulated crash after "
                                                    + call.name
                                                    + ", before result persistence");
                                    Runtime.getRuntime().halt(86);
                                }
                            });
            System.out.println("run_id: " + state.runId);
            switch (command) {
                case "start" -> {
                    store.save(state);
                    runtime.run(state);
                }

                case "resume" -> runtime.resume(state);
                case "approve", "reject" -> {
                    String defaultReason;

                    if (command.equals("reject")) {
                        defaultReason = "Пользователь отклонил действие";
                    } else {
                        defaultReason = "Пользователь разрешил действие";
                    }

                    String reason = options.getOrDefault("reason", defaultReason);
                    runtime.decide(state, command, reason);
                }

                case "recover" ->
                        runtime.recover(state, required(options, "choice"), options.get("changes"));
                case "tasks" -> {
                    AgentRuntime.requireCurrentVersion(state);
                }
                case "diff" -> {
                    AgentRuntime.requireCurrentVersion(state);
                    runtime.detectUncertain(state);
                    System.out.print(ChangeJournal.diff(state));
                    if (state.status.equals("WAIT_RECOVERY")) {
                        System.out.println("Неопределённые изменения:");
                        System.out.print(ChangeJournal.uncertainDiff(state, Policy.forRun(state)));
                    }
                }
                case "rollback" -> ChangeJournal.rollback(state, store);
                case "status" -> runtime.detectUncertain(state);
                default -> throw new IllegalArgumentException("Unknown command");
            }

            show(state, options.containsKey("history"));
        }
    }

    private static Map<String, String> options(String[] args) {
        Set<String> flags = Set.of("plan", "demo", "history");
        Set<String> values =
                Set.of(
                        "workspace",
                        "policy",
                        "mode",
                        "task",
                        "state-dir",
                        "run",
                        "reason",
                        "choice",
                        "changes",
                        "budget");
        Map<String, String> options = new HashMap<>();

        for (int i = 1; i < args.length; i++) {
            if (!args[i].startsWith("--")) {
                throw new IllegalArgumentException("Expected --option, got " + args[i]);
            }

            String key = args[i].substring(2);

            if (!flags.contains(key) && !values.contains(key)) {
                throw new IllegalArgumentException("Unknown option: " + key);
            }

            if (options.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate option: " + key);
            }

            if (flags.contains(key)) {
                options.put(key, "true");
            } else {
                if (++i >= args.length) {
                    throw new IllegalArgumentException("Missing value for --" + key);
                }

                options.put(key, args[i]);
            }
        }

        return options;
    }

    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);

        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Required: --" + key);
        }

        return value;
    }

    private static void show(RunState state, boolean history) throws Exception {
        System.out.println(
                "Статус: "
                        + state.status
                        + " | Фаза: "
                        + state.phase
                        + " | Режим: "
                        + state.mode
                        + " | Модель: "
                        + state.modelKind);
        if (state.plan != null
                && !state.plan.isNull()
                && (state.status.equals("WAIT_PLAN") || history)) {
            System.out.println("План:\n" + state.plan.toPrettyString());
        }

        if (state.pendingId != null) {
            RunState.Action a = state.actions.get(state.pendingId);
            System.out.println(
                    "Вызов " + a.call.id + ": " + a.call.name + "\n" + a.call.rawArguments);
            if (state.status.equals("WAIT_RECOVERY")) {
                System.out.print(ChangeJournal.uncertainDiff(state, Policy.forRun(state)));
                System.out.println(
                        "Результат неизвестен: проверьте файлы. recover --choice retry|fail|abort."
                                + " При изменениях укажите --changes accept|reject.");
            }
        }

        if (state.status.equals("WAIT_PLAN") || state.status.equals("WAIT_ACTION")) {
            System.out.println(
                    "Решение: approve --run "
                            + state.runId
                            + " или reject --run "
                            + state.runId
                            + " --reason 'причина'");
        }

        if (state.lastError != null) {
            System.out.println("Причина остановки: " + state.lastError + ".");
        }

        if (state.finalAnswer != null) {
            System.out.println(state.finalAnswer);
        }

        if (!state.tasks.isEmpty()) {
            System.out.print(TaskScheduler.checklist(state));
        }
        if (state.version == 2) {
            System.out.println(
                    "Бюджет: model="
                            + state.spent.modelRequests
                            + "/"
                            + state.limits.modelRequests
                            + ", tools="
                            + state.spent.toolCalls
                            + "/"
                            + state.limits.toolCalls
                            + ", effects="
                            + state.spent.sideEffects
                            + "/"
                            + state.limits.sideEffects
                            + ", bytes="
                            + state.spent.resultBytes
                            + "/"
                            + state.limits.resultBytes);
        }
        if (history) {
            System.out.println(Json.MAPPER.writeValueAsString(state));
        }
    }

    private static void help() {
        System.out.println(
                """
java -jar target/agent-runtime-1.0.0.jar <command> [options]
start --task 'задача' [--mode safe|auto] [--plan] [--demo]
      [--workspace workspace] [--policy policy.json] [--budget budget.json] [--state-dir .agent]
status --run UUID [--history]
resume --run UUID
approve --run UUID
reject --run UUID --reason 'причина'
recover --run UUID --choice retry|fail|abort [--changes accept|reject]
tasks --run UUID
diff --run UUID
rollback --run UUID
Все команды принимают --state-dir. Используйте тот же каталог при восстановлении.
--demo: фиксированный сценарий без LLM; без флага используется настоящий API.
""");
    }
}
