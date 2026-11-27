package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Security boundary independent of the agent loop. Bash is not an OS sandbox. */
final class Policy {
    // No file operands, shell operators, interpreters with arbitrary code, or nested commands.
    static final Set<String> COMMAND_CATALOG =
            Set.of("python3 -B -m unittest -v", "pwd", "true", "false");

    final Path root;

    final Set<String> commandsAllow;

    final Set<String> commandsDeny;

    final List<Path> allow;

    final List<Path> deny;

    final Set<Path> readOnly;

    final int timeoutSeconds;

    final int maxOutputBytes;

    Policy(Path workspace, Path config) throws IOException {
        root = workspace.toRealPath();

        if (config.toRealPath().startsWith(root)) {
            throw new IllegalArgumentException("Policy must be outside workspace");
        }

        JsonNode p = Json.MAPPER.readTree(config.toFile());
        commandsAllow = strings(p.path("commands").path("allow"));
        commandsDeny = strings(p.path("commands").path("deny"));
        allow = directories(p.path("directories").path("allow"));
        deny = directories(p.path("directories").path("deny"));
        readOnly = new HashSet<>();

        for (String path : strings(p.path("readOnlyFiles"))) {
            readOnly.add(resolve(path));
        }

        timeoutSeconds = p.path("bashTimeoutSeconds").asInt(10);
        maxOutputBytes = p.path("maxOutputBytes").asInt(32768);

        if (timeoutSeconds < 1
                || timeoutSeconds > 300
                || maxOutputBytes < 1
                || maxOutputBytes > 1_048_576) {
            throw new IllegalArgumentException("Invalid timeout/output limits");
        }
    }

    private static Set<String> strings(JsonNode n) {
        if (!n.isArray()) {
            throw new IllegalArgumentException("Policy lists must be arrays");
        }

        Set<String> result = new HashSet<>();

        for (JsonNode item : n) {
            if (!item.isTextual()) {
                throw new IllegalArgumentException("Policy entries must be strings");
            }

            result.add(item.asText());
        }

        return result;
    }

    private List<Path> directories(JsonNode n) throws IOException {
        List<Path> result = new ArrayList<>();

        for (String s : strings(n)) {
            Path path = resolve(s);

            if (!Files.isDirectory(path)) {
                throw new IllegalArgumentException("Policy directory does not exist: " + s);
            }

            result.add(path.toRealPath());
        }

        return result;
    }

    static Policy forRun(RunState state) throws IOException {
        Path workspace = Path.of(state.workspace);
        Policy policy = new Policy(workspace, Path.of(state.policyPath));
        if (!workspace.equals(policy.root)) {
            throw new IllegalArgumentException("Workspace canonical path changed");
        }
        return policy;
    }

    Path resolve(String input) throws IOException {
        if (!root.toRealPath().equals(root)) {
            throw new IllegalArgumentException("Workspace was replaced with a symbolic link");
        }
        if (input.isBlank()) {
            throw new IllegalArgumentException("Empty path");
        }

        Path relative = Path.of(input);

        if (relative.isAbsolute()) {
            throw new IllegalArgumentException("Absolute paths are forbidden");
        }

        for (Path part : relative) {
            if (part.toString().equals("..")) {
                throw new IllegalArgumentException("Parent traversal is forbidden");
            }
        }

        Path target = root.resolve(relative).normalize();

        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("Path escapes workspace");
        }

        Path cursor = root;

        for (Path part : root.relativize(target)) {
            cursor = cursor.resolve(part);

            if (Files.isSymbolicLink(cursor)) {
                throw new IllegalArgumentException("Symbolic links are forbidden: " + input);
            }

            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)
                    && !cursor.toRealPath().startsWith(root)) {
                throw new IllegalArgumentException("Canonical path escapes workspace");
            }
        }

        return target;
    }

    Path checkPath(String input, boolean write) throws IOException {
        Path target = resolve(input);

        if (deny.stream().anyMatch(target::startsWith)) {
            throw new IllegalArgumentException("Directory is denied: " + input);
        }

        if (allow.stream().noneMatch(target::startsWith)) {
            throw new IllegalArgumentException("Directory is not allowed: " + input);
        }

        if (write && readOnly.contains(target)) {
            throw new IllegalArgumentException("File is read-only: " + input);
        }

        // Refuse hard-linked files as an additional precaution against modifying aliases outside
        // workspace.
        if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            try {
                if (((Number) Files.getAttribute(target, "unix:nlink")).longValue() > 1) {
                    throw new IllegalArgumentException("Hard-linked files are forbidden");
                }
            } catch (UnsupportedOperationException ignored) {
                /* WSL/macOS support unix:nlink. */
            }
        }

        return target;
    }

    void check(String name, JsonNode args, String phase) throws IOException {
        Schemas.Tool tool = Schemas.validate(name, args);

        if (phase.equals("PLAN") && tool.sideEffect()) {
            throw new IllegalArgumentException("Plan Mode permits reading only; Bash is forbidden");
        }

        if (name.equals("submit_plan")) {
            if (!phase.equals("PLAN")) {
                throw new IllegalArgumentException(
                        "Plan submission is only available in Plan Mode");
            }
        } else if (name.equals("Bash")) {
            String command = args.path("command").asText();

            if (commandsDeny.contains(command)
                    || !commandsAllow.contains(command)
                    || !COMMAND_CATALOG.contains(command)) {
                throw new IllegalArgumentException(
                        "Command is not allowed as an exact simple command: " + command);
            }

            Path cwd = checkPath(args.path("cwd").asText(), false);

            if (!Files.isDirectory(cwd)) {
                throw new IllegalArgumentException("cwd is not a directory");
            }
        } else {
            Path path = checkPath(args.path("path").asText(), tool.sideEffect());

            if (name.equals("list_files")) {
                if (!Files.isDirectory(path)) {
                    throw new IllegalArgumentException("Not a directory");
                }
            } else if (name.equals("write_file")) {
                if (!Files.isDirectory(path.getParent())
                        || path.equals(root)
                        || Files.isDirectory(path)) {
                    throw new IllegalArgumentException(
                            "Write needs a file with an existing parent");
                }

                if (args.path("content")
                                .asText()
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                                .length
                        > 1_048_576) {
                    throw new IllegalArgumentException("File content exceeds 1 MiB");
                }
            } else if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("Not a regular file");
            }
        }
    }

    boolean needsApproval(String name, String mode) {
        if (!Set.of("safe", "auto").contains(mode)) {
            throw new IllegalArgumentException("Unknown execution mode");
        }

        return name.equals("delete_file")
                || (mode.equals("safe")
                        && Schemas.TOOLS.containsKey(name)
                        && Schemas.TOOLS.get(name).sideEffect());
    }
}
