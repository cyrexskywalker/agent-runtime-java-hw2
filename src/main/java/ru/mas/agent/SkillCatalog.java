package ru.mas.agent;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

final class SkillCatalog {
    static final String LOAD = "load_skill";

    static void discover(Path root, Set<String> disabled, RunState state, Path log)
            throws IOException {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> entries;
        try (var stream = Files.list(root)) {
            entries = stream.sorted().toList();
        }
        var catalog = Json.array();
        for (Path directory : entries) {
            String name = directory.getFileName().toString();
            if (disabled.contains(name)
                    || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try {
                Path file = directory.resolve("SKILL.md");
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(file) > 16000) {
                    throw new IOException("SKILL.md отсутствует или превышает 16 КБ");
                }
                String content = EventLog.redact(Files.readString(file));
                ObjectNode metadata = parse(name, content);
                catalog.add(
                        Json.obj()
                                .put("name", metadata.path("name").asText())
                                .put("description", metadata.path("description").asText()));
                state.skillFiles.put(name, content);
                EventLog.add(log, state, "skill_discovered", metadata);
            } catch (IllegalArgumentException | IOException e) {
                EventLog.add(
                        log,
                        state,
                        "skill_error",
                        Json.obj().put("name", name).put("error", e.getMessage()));
            }
        }
        if (state.extraTools.findValuesAsText("name").contains(LOAD)) {
            state.messages.add(
                    Json.message("user", "Additional optional skill catalog: " + catalog));
            return;
        }
        state.extraTools.add(
                Schemas.definition(
                        LOAD,
                        "Load one listed skill if relevant to the request. Optional.",
                        Schemas.object("name", Schemas.string())));
        state.messages.add(
                Json.message(
                        "user",
                        "Optional skill catalog (name and description only): "
                                + catalog
                                + ". Use load_skill only for a relevant skill before following its"
                                + " instructions."));
    }

    static void installed(ObjectNode installed, Set<String> disabled, RunState state, Path log)
            throws IOException {
        var catalog = Json.array();
        for (var item : installed.properties()) {
            var active = item.getValue().path("active");
            if (disabled.contains(item.getKey()) || !active.isObject()) {
                continue;
            }
            String body = EventLog.redact(active.path("content").asText());
            ObjectNode metadata = parse(item.getKey(), body);
            state.skillFiles.put(item.getKey(), body);
            catalog.add(
                    Json.obj()
                            .put("name", metadata.path("name").asText())
                            .put("description", metadata.path("description").asText()));
            EventLog.add(log, state, "skill_discovered", metadata);
        }
        if (!catalog.isEmpty()) {
            state.messages.add(
                    Json.message("user", "Installed skill revisions (optional): " + catalog));
        }
    }

    static ObjectNode parse(String name, String content) {
        String[] parts = content.replace("\r\n", "\n").split("(?m)^---[ \\t]*$", 3);
        if (parts.length != 3
                || !parts[0].isBlank()
                || parts[2].isBlank()
                || !name.matches("[a-z0-9]+(?:-[a-z0-9]+)*")
                || name.length() > 64) {
            throw new IllegalArgumentException("Некорректный SKILL.md: " + name);
        }
        String declared = "";
        String description = "";
        boolean inDescription = false;
        for (String line : parts[1].split("\n")) {
            if (line.startsWith("name:")) {
                declared = scalar(line.substring(5));
                inDescription = false;
            } else if (line.startsWith("description:")) {
                description = scalar(line.substring(12));
                inDescription = Set.of(">", ">-", "|", "|-").contains(description);
                if (inDescription) {
                    description = "";
                }
            } else if (inDescription && !line.isEmpty() && Character.isWhitespace(line.charAt(0))) {
                description = (description + " " + line.strip()).strip();
            } else if (!line.isBlank()) {
                inDescription = false;
            }
        }
        if (!name.equals(declared) || description.isEmpty() || description.length() > 1024) {
            throw new IllegalArgumentException("Проверьте name и description в " + name);
        }
        return Json.obj()
                .put("name", name)
                .put("description", description)
                .put("sha256", hash(content));
    }

    private static String scalar(String text) {
        String value = text.strip();
        if (value.length() >= 2
                && ((value.startsWith("\"") && value.endsWith("\""))
                        || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    static String hash(String content) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
