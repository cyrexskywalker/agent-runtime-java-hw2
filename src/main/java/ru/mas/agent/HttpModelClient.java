package ru.mas.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

final class HttpModelClient implements ModelClient {
    private final HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

    private record Settings(String base, String model, String key) {}

    private final Settings settings;
    private final Duration requestInterval = requestInterval();
    private long lastRequestStart;

    HttpModelClient() {
        settings = null;
    }

    HttpModelClient(String base, String model, String key) {
        settings = new Settings(base, model, key);
    }

    public ObjectNode respond(RunState state) throws Exception {
        Settings config;

        if (settings == null) {
            config =
                    new Settings(
                            env("OPENAI_BASE_URL"), env("OPENAI_MODEL"), env("OPENAI_API_KEY"));
        } else {
            config = settings;
        }

        String base = config.base();
        String model = config.model();
        String key = config.key();
        URI uri = URI.create(base.replaceAll("/+$", "") + "/chat/completions");
        boolean local =
                "localhost".equals(uri.getHost())
                        || "127.0.0.1".equals(uri.getHost())
                        || "[::1]".equals(uri.getHost());
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException(
                    "API base URL must not contain credentials, query or fragment");
        }
        if (!"https".equals(uri.getScheme()) && !(local && "http".equals(uri.getScheme()))) {
            throw new IllegalArgumentException("Use HTTPS, or HTTP on localhost for a local model");
        }

        ObjectNode body = Json.obj().put("model", model).put("tool_choice", "auto");
        body.set("messages", state.messages);
        var tools = Schemas.definitions();
        tools.addAll(state.extraTools);
        body.set("tools", tools);
        HttpRequest request =
                HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(120))
                        .header("Authorization", "Bearer " + key)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                        .build();
        waitForRequestSlot();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() == 429) {
            String retry = response.headers().firstValue("Retry-After").orElse("");
            if (retry.matches("[0-9]{1,6}")) {
                throw new IllegalStateException(
                        "Model API returned HTTP 429; retry after " + retry + "s");
            }
            throw new IllegalStateException(
                    "Model API returned HTTP 429; retry after the provider limit resets");
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "Model API returned HTTP "
                            + response.statusCode()
                            + "; check endpoint, credentials and model");
        }

        JsonNode payload = Json.parse(EventLog.redact(response.body()));
        if (!state.modelAttempts.isEmpty()) {
            RunState.ModelAttempt attempt = state.modelAttempts.getLast();
            JsonNode usage = payload.path("usage");
            if (usage.path("prompt_tokens").canConvertToLong()
                    && usage.path("prompt_tokens").asLong() >= 0) {
                attempt.inputTokens = usage.path("prompt_tokens").asLong();
            }
            if (usage.path("completion_tokens").canConvertToLong()
                    && usage.path("completion_tokens").asLong() >= 0) {
                attempt.outputTokens = usage.path("completion_tokens").asLong();
            }
        }
        JsonNode choice = payload.path("choices").path(0);

        if (choice.path("finish_reason").asText().equals("length")) {
            throw new IllegalStateException(
                    "Model response was cut short; resume with suitable model settings");
        }

        JsonNode message = choice.path("message");

        if (!message.isObject()) {
            throw new IllegalStateException("API response has no assistant message");
        }

        // Keep only interoperable assistant fields, not provider-specific metadata.
        ObjectNode result = Json.obj().put("role", "assistant");
        result.set("content", message.path("content"));

        if (message.has("tool_calls")) {
            result.set("tool_calls", message.get("tool_calls"));
        }

        return result;
    }

    private static Duration requestInterval() {
        String interval = System.getenv("AGENT_REQUEST_INTERVAL_MS");
        if (interval == null || interval.isBlank()) {
            return Duration.ZERO;
        }
        int millis = Integer.parseInt(interval);
        if (millis < 0 || millis > 15000) {
            throw new IllegalArgumentException(
                    "AGENT_REQUEST_INTERVAL_MS must be between 0 and 15000");
        }
        return Duration.ofMillis(millis);
    }

    private void waitForRequestSlot() throws InterruptedException {
        if (requestInterval.isZero()) {
            return;
        }
        if (lastRequestStart != 0) {
            long remaining = requestInterval.toNanos() - (System.nanoTime() - lastRequestStart);
            if (remaining > 0) {
                Thread.sleep(Duration.ofNanos(remaining));
            }
        }
        lastRequestStart = System.nanoTime();
    }

    private String env(String name) {
        String value = System.getenv(name);

        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set environment variable " + name + " or use --demo");
        }

        return value;
    }
}
