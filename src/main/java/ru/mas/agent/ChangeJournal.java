package ru.mas.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

public final class ChangeJournal {
    private static final long MAX_FILE_BYTES = 16 * 1024 * 1024;
    private static final long MAX_TREE_BYTES = 64 * 1024 * 1024;

    public static final class FileImage {
        public String content;
        public String sha256;
        public String permissions;
    }

    public static final class Tree {
        public Map<String, FileImage> files = new LinkedHashMap<>();
    }

    public static final class Event {
        public String toolCallId;
        public int attempt;
        public List<String> paths = new ArrayList<>();
    }

    public static final class Data {
        public Tree expected;
        public Map<String, FileImage> originals = new LinkedHashMap<>();
        public Map<String, FileImage> latest = new LinkedHashMap<>();
        public List<Event> events = new ArrayList<>();
        public String rollbackStatus = "NONE";
    }

    static Tree snapshot(Policy policy) throws IOException {
        Tree tree = new Tree();
        long[] size = {0};
        Files.walkFileTree(
                policy.root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            Path directory, BasicFileAttributes attrs) {
                        if (policy.deny.stream().anyMatch(directory::startsWith)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        boolean accessible =
                                policy.allow.stream()
                                        .anyMatch(
                                                allowed ->
                                                        directory.startsWith(allowed)
                                                                || allowed.startsWith(directory));
                        if (!accessible) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                            throws IOException {
                        if (policy.allow.stream().noneMatch(file::startsWith)
                                || policy.deny.stream().anyMatch(file::startsWith)) {
                            return FileVisitResult.CONTINUE;
                        }
                        String relative = policy.root.relativize(file).toString();
                        policy.checkPath(relative, false);
                        if (!attrs.isRegularFile()) {
                            throw new IOException("Unsupported workspace entry: " + relative);
                        }
                        FileImage image = read(file);
                        size[0] += Base64.getDecoder().decode(image.content).length;
                        if (size[0] > MAX_TREE_BYTES) {
                            throw new IOException("Workspace snapshot exceeds 64 MiB");
                        }
                        tree.files.put(relative, image);
                        return FileVisitResult.CONTINUE;
                    }
                });
        return tree;
    }

    private static FileImage read(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
            throw new IOException("Not a regular file: " + path);
        }
        byte[] bytes;
        try (var stream = Files.newInputStream(path)) {
            bytes = stream.readNBytes((int) MAX_FILE_BYTES + 1);
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new IOException("Snapshot file exceeds 16 MiB: " + path);
        }
        FileImage image = new FileImage();
        image.content = Base64.getEncoder().encodeToString(bytes);
        try {
            image.sha256 =
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        image.permissions = PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
        return image;
    }

    static boolean same(FileImage first, FileImage second) {
        if (first == null || second == null) {
            return first == second;
        }
        return first.sha256.equals(second.sha256)
                && Objects.equals(first.permissions, second.permissions);
    }

    static List<String> changed(Tree before, Tree after) {
        Set<String> paths = new TreeSet<>(before.files.keySet());
        paths.addAll(after.files.keySet());
        List<String> changed = new ArrayList<>();
        for (String path : paths) {
            if (!same(before.files.get(path), after.files.get(path))) {
                changed.add(path);
            }
        }
        return changed;
    }

    static Tree prepare(RunState state, Policy policy) throws IOException {
        Tree current = snapshot(policy);
        if (state.journal.expected == null) {
            throw new Conflict("Run has no initial snapshot; start a new run");
        }
        List<String> changes = changed(state.journal.expected, current);
        if (!changes.isEmpty()) {
            throw new Conflict("Workspace changed outside this run: " + changes);
        }
        return current;
    }

    static void record(RunState state, RunState.Action action, Tree before, Tree after) {
        List<String> paths = changed(before, after);
        for (String path : paths) {
            if (!state.journal.originals.containsKey(path)) {
                state.journal.originals.put(path, before.files.get(path));
            }
            state.journal.latest.put(path, after.files.get(path));
        }
        if (!paths.isEmpty()) {
            Event event = new Event();
            event.toolCallId = action.call.id;
            event.attempt = action.attempts.size();
            event.paths = paths;
            state.journal.events.add(event);
        }
        state.journal.expected = after;
    }

    static String diff(RunState state) {
        Tree original = new Tree();
        Tree latest = new Tree();
        state.journal.originals.forEach(
                (path, image) -> {
                    if (image != null) {
                        original.files.put(path, image);
                    }
                });
        state.journal.latest.forEach(
                (path, image) -> {
                    if (image != null) {
                        latest.files.put(path, image);
                    }
                });
        return diff(original, latest);
    }

    static String diff(Tree before, Tree after) {
        StringBuilder result = new StringBuilder();
        for (String path : changed(before, after)) {
            FileImage old = before.files.get(path);
            FileImage current = after.files.get(path);
            result.append("--- a/").append(path).append('\n');
            result.append("+++ b/").append(path).append('\n');
            if (old != null) {
                result.append("old sha256: ").append(old.sha256).append('\n');
                lines(result, old, "-");
            }
            if (current != null) {
                result.append("new sha256: ").append(current.sha256).append('\n');
                lines(result, current, "+");
            }
        }
        if (result.isEmpty()) {
            return "Изменений нет.\n";
        }
        return result.toString();
    }

    private static void lines(StringBuilder output, FileImage image, String prefix) {
        byte[] bytes = Base64.getDecoder().decode(image.content);
        if (bytes.length > 65_536) {
            output.append(prefix)
                    .append("[file content omitted: ")
                    .append(bytes.length)
                    .append(" bytes]\n");
            return;
        }
        String content = new String(bytes, StandardCharsets.UTF_8);
        if (content.indexOf('\0') >= 0) {
            output.append(prefix).append("[binary file]\n");
            return;
        }
        content.lines().forEach(line -> output.append(prefix).append(line).append('\n'));
    }

    static String uncertainDiff(RunState state, Policy policy) throws IOException {
        if (state.pendingId == null) {
            return "";
        }
        RunState.Action action = state.actions.get(state.pendingId);
        if (action == null || action.attempts.isEmpty()) {
            return "";
        }
        Tree before = action.attempts.getLast().beforeTree;
        if (before == null) {
            return "Изменений файлов не ожидается.\n";
        }
        return diff(before, snapshot(policy));
    }

    static void rollback(RunState state, RunStore store) throws Exception {
        if (state.version != 2 || state.journal.expected == null) {
            throw new IllegalStateException("This run has no change journal");
        }
        for (RunState.Action action : state.actions.values()) {
            if (action.status.equals("STARTED")) {
                throw new IllegalStateException("Resolve the uncertain call before rollback");
            }
        }
        if (state.journal.rollbackStatus.equals("COMPLETED")) {
            return;
        }
        Policy policy = Policy.forRun(state);
        List<String> paths = new ArrayList<>(state.journal.originals.keySet());
        paths.removeIf(
                path -> same(state.journal.originals.get(path), state.journal.latest.get(path)));
        Map<String, Path> targets = new LinkedHashMap<>();
        for (String path : paths) {
            Path target = policy.checkPath(path, true);
            FileImage actual = read(target);
            boolean matchesLatest = same(actual, state.journal.latest.get(path));
            boolean alreadyRestored =
                    state.journal.rollbackStatus.equals("STARTED")
                            && same(actual, state.journal.originals.get(path));
            if (!matchesLatest && !alreadyRestored) {
                throw new Conflict("Rollback conflict: " + path + "; no files were overwritten");
            }
            if (!Files.isDirectory(target.getParent())) {
                throw new Conflict("Rollback parent directory is missing: " + path);
            }
            targets.put(path, target);
        }
        state.journal.rollbackStatus = "STARTED";
        state.status = "ROLLING_BACK";
        store.save(state);
        for (Map.Entry<String, Path> target : targets.entrySet()) {
            restore(target.getValue(), state.journal.originals.get(target.getKey()));
        }
        state.journal.rollbackStatus = "COMPLETED";
        state.status = "ROLLED_BACK";
        state.pendingId = null;
        store.save(state);
    }

    private static void restore(Path path, FileImage image) throws IOException {
        if (image == null) {
            Files.deleteIfExists(path);
            return;
        }
        Path temporary = Files.createTempFile(path.getParent(), ".agent-restore-", ".tmp");
        try {
            Files.write(temporary, Base64.getDecoder().decode(image.content));
            Files.setPosixFilePermissions(
                    temporary, PosixFilePermissions.fromString(image.permissions));
            Files.move(
                    temporary,
                    path,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static final class Conflict extends IOException {
        Conflict(String message) {
            super(message);
        }
    }
}
