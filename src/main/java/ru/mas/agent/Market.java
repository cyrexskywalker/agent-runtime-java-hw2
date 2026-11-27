package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

final class Market {
    static final String SEARCH = "market_search";
    static final String INSTALL = "market_install";
    private static final Path ROOT = TrackerSession.DATA.resolve("market");

    static synchronized ObjectNode check(ObjectNode settings, boolean force) throws IOException {
        ObjectNode output = Json.obj();
        if (!force && !settings.path("marketCheck").asBoolean()) {
            return output.put("status", "disabled");
        }
        try (var lock = lock()) {
            ObjectNode state = state();
            JsonNode catalog;
            try {
                catalog = catalog(settings);
            } catch (Exception e) {
                record("check_error", "", null, null, e.getMessage());
                return output.put("status", "error").put("error", e.getMessage());
            }
            var news = output.putArray("news");
            var candidates = output.putArray("candidates");
            var errors = output.putArray("errors");
            ObjectNode known = (ObjectNode) state.path("known");
            for (var item : catalog.properties()) {
                String name = item.getKey();
                try {
                    ObjectNode next = pack(settings, name);
                    String oldHash = known.path(name).asText("");
                    if (oldHash.isEmpty()) {
                        news.add(name);
                    }
                    known.put(name, next.path("sha256").asText());
                    if (!state.path("installed").path(name).has("active")) {
                        continue;
                    }
                    ObjectNode installed = entry(state, name);
                    JsonNode active = installed.path("active");
                    JsonNode candidate = installed.path("candidate");
                    if (!active.isMissingNode()
                            && !same(active, next)
                            && !same(installed.path("blocked"), next)) {
                        if (!same(candidate, next)) {
                            record("candidate", name, active, next, "awaiting eval");
                        }
                        installed.set("candidate", next);
                        candidates.add(name);
                    } else if (!candidate.isMissingNode() && !same(candidate, next)) {
                        installed.remove("candidate");
                    }
                } catch (Exception e) {
                    errors.add(name + ": " + e.getMessage());
                    record("package_error", name, null, null, e.getMessage());
                }
            }
            save(state);
            record(
                    "check",
                    settings.path("marketVersion").asText(),
                    null,
                    null,
                    "news=" + news + ", candidates=" + candidates);
            var decisions = output.putArray("decisions");
            for (JsonNode candidate : candidates) {
                String name = candidate.asText();
                ObjectNode item = entry(state, name);
                if (!settings.path("autoUpdate").asBoolean()
                        && !Files.isRegularFile(
                                checkDirectory(name, item).resolve("decision.json"))) {
                    continue;
                }
                try {
                    ObjectNode result = compare(state, name, true);
                    if (result.has("accepted")) {
                        decisions.add(result);
                    }
                } catch (Exception e) {
                    errors.add(name + ": " + e.getMessage());
                }
            }
            output.put("status", "checked");
            state.set("lastCheck", output);
            save(state);
            return output;
        }
    }

    static synchronized ObjectNode search(ObjectNode settings, String query) throws IOException {
        ObjectNode state = state();
        ObjectNode output = Json.obj();
        var matches = output.putArray("matches");
        String term = query.strip().toLowerCase(java.util.Locale.ROOT);
        for (var item : catalog(settings).properties()) {
            String name = item.getKey();
            if (state.path("installed").path(name).has("active")) {
                continue;
            }
            try {
                ObjectNode pack = pack(settings, name);
                if ((name + " " + pack.path("description").asText())
                        .toLowerCase(java.util.Locale.ROOT)
                        .contains(term)) {
                    pack.remove("content");
                    matches.add(pack);
                }
            } catch (IllegalArgumentException | IOException e) {
                record("package_error", name, null, null, e.getMessage());
            }
        }
        return output;
    }

    static synchronized ObjectNode command(ObjectNode settings, String command) throws Exception {
        String[] parts = command.strip().split("\\s+", 3);
        if (parts.length == 1 || parts[1].equals("status")) {
            return status();
        }
        if (parts[1].equals("check")) {
            return check(settings, true);
        }
        if (parts.length != 3) {
            throw new IllegalArgumentException("/market search|install|eval|rollback NAME");
        }
        return switch (parts[1]) {
            case "search" -> search(settings, parts[2]);
            case "install" -> install(settings, parts[2]);
            case "eval" -> evaluate(parts[2]);
            case "rollback" -> rollback(parts[2]);
            default -> throw new IllegalArgumentException("Неизвестная команда маркета");
        };
    }

    static synchronized ObjectNode install(ObjectNode settings, String name) throws IOException {
        try (var lock = lock()) {
            ObjectNode state = state();
            ObjectNode node = entry(state, name);
            if (node.has("active")) {
                return Json.obj().put("status", "already_installed").put("name", name);
            }
            ObjectNode version = pack(settings, name);
            node.set("active", version);
            save(state);
            record("installed", name, null, version, "first installation");
            return Json.obj()
                    .put("status", "installed")
                    .put("name", name)
                    .put("version", version.path("version").asText());
        }
    }

    static synchronized ObjectNode rollback(String name) throws IOException {
        try (var lock = lock()) {
            ObjectNode state = state();
            ObjectNode node = entry(state, name);
            if (!node.has("previous")) {
                throw new IllegalArgumentException("Нет принятого обновления для отката");
            }
            JsonNode active = node.get("active");
            JsonNode previous = node.get("previous");
            restorePrevious(node);
            save(state);
            record("rollback", name, active, previous, "explicit rollback");
            return Json.obj().put("status", "rolled_back").put("name", name);
        }
    }

    static synchronized ObjectNode evaluate(String name) throws IOException {
        try (var lock = lock()) {
            return compare(state(), name, false);
        }
    }

    private static ObjectNode compare(ObjectNode state, String name, boolean automatic)
            throws IOException {
        ObjectNode node = entry(state, name);
        JsonNode current = node.path("active");
        JsonNode next = node.path("candidate");
        if (current.isMissingNode() || next.isMissingNode()) {
            throw new IllegalArgumentException("Нет кандидата для проверки: " + name);
        }
        Path output = checkDirectory(name, node);
        String key = output.getFileName().toString();
        node.put("check", key);
        save(state);
        Path report = output.resolve("decision.json");
        if (Files.isRegularFile(report)) {
            JsonNode decision = Json.MAPPER.readTree(report.toFile());
            if (applyVerified(node, decision)) {
                save(state);
                record("decision", name, current, next, decision.path("reason").asText());
                return (ObjectNode) decision;
            }
            throw new IOException("Отчёт относится к другому кандидату или не завершён");
        }
        if (automatic && Files.exists(output.resolve("launch.json"))) {
            return Json.obj().put("status", "waiting_or_paused").put("check", key);
        }
        Files.createDirectories(output);
        Path a = stage(output.resolve("versions/A"), name, current);
        Path b = stage(output.resolve("versions/B"), name, next);
        if (EvalJobs.start(output, a, b, name)) {
            Files.writeString(
                    output.resolve("launch.json"),
                    Json.obj().put("time", Instant.now().toString()).toString());
            record("evaluation_started", name, current, next, key);
        }
        return Json.obj().put("status", "evaluation_running").put("check", key);
    }

    static boolean applyVerified(ObjectNode node, JsonNode decision) {
        JsonNode current = node.path("active");
        JsonNode next = node.path("candidate");
        if (!current.hasNonNull("sha256")
                || !next.hasNonNull("sha256")
                || !decision.path("baseline_sha").equals(current.path("sha256"))
                || !decision.path("candidate_sha").equals(next.path("sha256"))
                || decision.path("trials").asInt() != 30
                || !decision.path("accepted").isBoolean()) {
            return false;
        }
        node.set("lastDecision", decision);
        node.remove("candidate");
        if (decision.path("accepted").asBoolean()) {
            node.set("previous", current);
            node.set("active", next);
        } else {
            node.set("blocked", next);
        }
        return true;
    }

    static void restorePrevious(ObjectNode node) {
        JsonNode active = node.get("active");
        JsonNode previous = node.remove("previous");
        node.set("active", previous);
        node.set("blocked", active);
        node.remove("candidate");
    }

    private static Path checkDirectory(String name, ObjectNode node) {
        String previous = node.path("active").path("sha256").asText().substring(0, 12);
        String candidate = node.path("candidate").path("sha256").asText().substring(0, 12);
        return ROOT.resolve("checks").resolve(name + "-" + previous + "-" + candidate);
    }

    private static Path stage(Path directory, String name, JsonNode version) throws IOException {
        Path target = directory.resolve(name);
        Files.createDirectories(target);
        Files.writeString(target.resolve("SKILL.md"), version.path("content").asText());
        return directory;
    }

    static synchronized ObjectNode status() throws IOException {
        ObjectNode result = state();
        for (var item : result.path("installed").properties()) {
            ObjectNode row = (ObjectNode) item.getValue();
            for (String field : new String[] {"active", "previous", "candidate", "blocked"}) {
                if (row.path(field).isObject()) {
                    ((ObjectNode) row.path(field)).remove("content");
                }
            }
        }
        return result;
    }

    static synchronized ObjectNode active() throws IOException {
        return (ObjectNode) state().path("installed");
    }

    private static ObjectNode entry(ObjectNode state, String name) {
        checkName(name);
        return ((ObjectNode) state.path("installed")).withObjectProperty(name);
    }

    private static void checkName(String name) {
        if (!name.matches("[a-z0-9]+(?:-[a-z0-9]+)*") || name.length() > 64) {
            throw new IllegalArgumentException("Неверное имя скилла");
        }
    }

    private static Path source(ObjectNode settings) throws IOException {
        String version = settings.path("marketVersion").asText("v1");
        if (!version.matches("v[0-9]{1,3}")) {
            throw new IOException("Неверная версия каталога");
        }
        Path base = Path.of("market").toRealPath();
        Path root = base.resolve(version);
        if (!root.toRealPath().equals(root)) {
            throw new IOException("Каталог по символической ссылке запрещён");
        }
        return root;
    }

    private static JsonNode catalog(ObjectNode settings) throws IOException {
        Path index = source(settings).resolve("index.json");
        if (!index.toRealPath().equals(index) || Files.size(index) > 32768) {
            throw new IOException("Некорректный файл каталога");
        }
        JsonNode catalog = Json.MAPPER.readTree(index.toFile());
        if (!catalog.isObject() || catalog.size() > 100) {
            throw new IOException("Некорректный каталог");
        }
        return catalog;
    }

    private static ObjectNode pack(ObjectNode settings, String name) throws IOException {
        checkName(name);
        String version = catalog(settings).path(name).asText();
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
            throw new IOException("Версия пакета отсутствует или неверна");
        }
        Path base = source(settings).toRealPath();
        Path path = base.resolve(name).resolve("SKILL.md");
        if (!path.toRealPath().equals(path)
                || !Files.isRegularFile(path)
                || Files.size(path) > 16000) {
            throw new IOException("Некорректный файл пакета");
        }
        String content = Files.readString(path);
        return SkillCatalog.parse(name, content)
                .put("source", "market/" + settings.path("marketVersion").asText("v1"))
                .put("version", version)
                .put("content", content);
    }

    private static boolean same(JsonNode a, JsonNode b) {
        return a.hasNonNull("sha256")
                && a.path("sha256").equals(b.path("sha256"))
                && a.path("version").equals(b.path("version"));
    }

    private static ObjectNode state() throws IOException {
        Path path = ROOT.resolve("state.json");
        if (Files.isRegularFile(path)) {
            return (ObjectNode) Json.MAPPER.readTree(path.toFile());
        }
        ObjectNode result = Json.obj();
        result.putObject("installed");
        result.putObject("known");
        return result;
    }

    private static void save(ObjectNode state) throws IOException {
        Path temp = Files.createTempFile(ROOT, "market-", ".tmp");
        Files.writeString(temp, state.toPrettyString());
        Files.move(
                temp,
                ROOT.resolve("state.json"),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    private static void record(String type, String name, JsonNode old, JsonNode next, String result)
            throws IOException {
        ObjectNode event =
                Json.obj()
                        .put("id", UUID.randomUUID().toString())
                        .put("time", Instant.now().toString())
                        .put("type", type)
                        .put("name", name)
                        .put("result", result);
        for (var item :
                Map.of(
                                "old",
                                java.util.Optional.ofNullable(old),
                                "new",
                                java.util.Optional.ofNullable(next))
                        .entrySet()) {
            if (item.getValue().isPresent()) {
                JsonNode value = item.getValue().get();
                event.putObject(item.getKey())
                        .put("version", value.path("version").asText())
                        .put("sha256", value.path("sha256").asText());
            }
        }
        Files.writeString(
                ROOT.resolve("events.jsonl"),
                EventLog.redact(event.toString()) + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    private static Lock lock() throws IOException {
        Files.createDirectories(ROOT);
        var channel =
                FileChannel.open(
                        ROOT.resolve("market.lock"),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE);
        try {
            return new Lock(channel, channel.lock());
        } catch (Exception e) {
            channel.close();
            throw e;
        }
    }

    private record Lock(FileChannel channel, java.nio.channels.FileLock lock)
            implements AutoCloseable {
        @Override
        public void close() throws IOException {
            lock.close();
            channel.close();
        }
    }
}
