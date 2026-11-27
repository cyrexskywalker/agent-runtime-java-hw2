package ru.mas.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class EvalJobs {
    private static final Map<Path, Process> JOBS = new LinkedHashMap<>();

    static synchronized boolean start(Path output, Path baseline, Path candidate, String skill)
            throws IOException {
        Process previous = JOBS.get(output);
        if (previous != null && previous.isAlive()) {
            return false;
        }
        for (String name : List.of("OPENAI_BASE_URL", "OPENAI_API_KEY", "OPENAI_MODEL")) {
            if (System.getenv(name) == null || System.getenv(name).isBlank()) {
                throw new IOException("Настройте " + name + " перед запуском eval");
            }
        }
        Files.createDirectories(output);
        List<String> command =
                new ArrayList<>(
                        List.of("python3", "-B", "eval/run.py", "--output", output.toString()));
        if (skill != null) {
            command.addAll(
                    List.of(
                            "--compare",
                            skill,
                            "--baseline",
                            baseline.toString(),
                            "--candidate",
                            candidate.toString()));
        }
        Process process =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(
                                ProcessBuilder.Redirect.appendTo(
                                        output.resolve("runner.log").toFile()))
                        .start();
        JOBS.put(output, process);
        return true;
    }
}
