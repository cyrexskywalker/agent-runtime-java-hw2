package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class ToolExecutor {
    ObjectNode execute(Policy policy, String name, JsonNode args, String phase) throws Exception {
        return execute(policy, name, args, phase, policy.maxOutputBytes);
    }

    ObjectNode execute(Policy policy, String name, JsonNode args, String phase, int outputLimit)
            throws Exception {
        // Revalidate at the execution boundary, including schema.
        policy.check(name, args, phase);

        return switch (name) {
            case "list_files" -> list(policy, args.path("path").asText(), outputLimit);
            case "read_file" -> {
                try (InputStream in =
                        Files.newInputStream(policy.checkPath(args.path("path").asText(), false))) {
                    byte[] bytes = in.readNBytes(outputLimit + 1);
                    yield Json.obj()
                            .put("ok", true)
                            .put(
                                    "content",
                                    new String(
                                            bytes,
                                            0,
                                            Math.min(bytes.length, outputLimit),
                                            StandardCharsets.UTF_8))
                            .put("truncated", bytes.length > outputLimit);
                }
            }

            case "write_file" -> {
                Files.writeString(
                        policy.checkPath(args.path("path").asText(), true),
                        args.path("content").asText());
                yield Json.obj().put("ok", true).put("path", args.path("path").asText());
            }

            case "delete_file" -> {
                Files.delete(policy.checkPath(args.path("path").asText(), true));
                yield Json.obj().put("ok", true).put("deleted", args.path("path").asText());
            }

            case "Bash" ->
                    bash(
                            args.path("command").asText(),
                            policy.checkPath(args.path("cwd").asText(), false),
                            policy.timeoutSeconds,
                            outputLimit);
            default -> throw new IllegalArgumentException("No executor for " + name);
        };
    }

    private ObjectNode list(Policy p, String input, int outputLimit) throws IOException {
        ArrayNode files = Json.array();
        int bytes = 0;
        boolean truncated = false;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(p.checkPath(input, false))) {
            for (Path child : stream) {
                String relative = p.root.relativize(child).toString();

                try {
                    p.checkPath(relative, false);
                } catch (IllegalArgumentException ignored) {
                    continue;
                }

                int size = relative.getBytes(StandardCharsets.UTF_8).length;

                if (bytes + size > outputLimit) {
                    truncated = true;
                    break;
                }

                bytes += size;
                files.add(relative);
            }
        }

        ObjectNode result = Json.obj().put("ok", true).put("truncated", truncated);
        result.set("files", files);

        return result;
    }

    static ObjectNode bash(String command, Path cwd, int seconds, int limit) throws Exception {
        ProcessBuilder pb =
                new ProcessBuilder("/bin/bash", "--noprofile", "--norc", "-c", command)
                        .directory(cwd.toFile());
        // Do not inherit API keys or BASH_ENV/PYTHONPATH from the agent process.
        String path = System.getenv("PATH");
        pb.environment().clear();

        if (path == null) {
            path = "/usr/bin:/bin";
        }

        pb.environment().put("PATH", path);
        pb.environment().put("LANG", "C.UTF-8");
        pb.environment().put("PYTHONDONTWRITEBYTECODE", "1");
        Process process = pb.start();
        process.getOutputStream().close();
        Capture capture = new Capture(limit);
        Thread out =
                Thread.ofVirtual()
                        .start(() -> capture.drain(process.getInputStream(), capture.stdout));
        Thread err =
                Thread.ofVirtual()
                        .start(() -> capture.drain(process.getErrorStream(), capture.stderr));
        boolean timedOut;

        try {
            timedOut = !process.waitFor(seconds, TimeUnit.SECONDS);

            if (timedOut) {
                stop(process);
            }

            out.join(1000);
            err.join(1000);

            if (out.isAlive() || err.isAlive()) {
                capture.truncated = true;
                process.getInputStream().close();
                process.getErrorStream().close();
                out.join(200);
                err.join(200);
            }

            synchronized (capture) {
                return Json.obj()
                        .put("ok", !timedOut && process.exitValue() == 0)
                        .put("stdout", capture.stdout.toString(StandardCharsets.UTF_8))
                        .put("stderr", capture.stderr.toString(StandardCharsets.UTF_8))
                        .put("exitCode", process.exitValue())
                        .put("timedOut", timedOut)
                        .put("truncated", capture.truncated);
            }
        } finally {
            if (process.isAlive()) {
                stop(process);
            }
        }
    }

    private static void stop(Process process) throws InterruptedException {
        List<ProcessHandle> children = process.descendants().toList();
        children.forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        process.waitFor();
    }

    private static final class Capture {
        final ByteArrayOutputStream stdout = new ByteArrayOutputStream();

        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int remaining;

        volatile boolean truncated;

        Capture(int limit) {
            remaining = limit;
        }

        void drain(InputStream input, ByteArrayOutputStream target) {
            try (input) {
                byte[] buffer = new byte[4096];
                int count;

                while ((count = input.read(buffer)) != -1) {
                    synchronized (this) {
                        int kept = Math.min(count, remaining);
                        target.write(buffer, 0, kept);
                        remaining -= kept;

                        if (kept < count) {
                            truncated = true;
                        }
                    }
                }
            } catch (IOException ignored) {
                truncated = true;
            }
        }
    }
}
