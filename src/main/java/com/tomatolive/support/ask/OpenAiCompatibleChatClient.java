package com.tomatolive.support.ask;

import com.tomatolive.support.ask.LlmException.Kind;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * One thin client for every OpenAI-compatible chat-completions endpoint (Gemini's compatibility
 * layer and Groq). Plain {@code java.net.http} so each call gets its own deadline, and the
 * whole exchange (body included) is cut off when it runs out. One retry on a 5xx, none on a 429.
 */
final class OpenAiCompatibleChatClient implements LlmClient {

    private static final int MAX_ATTEMPTS = 2;

    private final String provider;
    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final boolean toolMessageName;
    private final Double temperature;
    private final HttpClient http;
    private final JsonMapper mapper;
    private final MeterRegistry meters;

    /**
     * @param toolMessageName whether tool messages keep their {@code name} field: Groq rejects it, Gemini wants it
     * @param temperature sampling temperature, or null to leave it out and use the provider default
     */
    OpenAiCompatibleChatClient(
            String provider,
            String baseUrl,
            String apiKey,
            String model,
            boolean toolMessageName,
            Double temperature,
            Duration connectTimeout,
            JsonMapper mapper,
            MeterRegistry meters) {
        this.provider = provider;
        this.endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions");
        this.apiKey = apiKey;
        this.model = model;
        this.toolMessageName = toolMessageName;
        this.temperature = temperature;
        this.http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.mapper = mapper;
        this.meters = meters;
    }

    @Override
    public String provider() {
        return provider;
    }

    @Override
    public AssistantTurn chat(List<JsonNode> messages, JsonNode tools, Duration timeout) {
        String body = body(messages, tools);
        long deadline = System.nanoTime() + timeout.toNanos();
        LlmException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                throw count(new LlmException(Kind.TIMEOUT, "LLM call budget exhausted"));
            }
            try {
                return parse(exchange(body, Duration.ofNanos(remainingNanos)));
            } catch (LlmException e) {
                last = e;
                if (e.kind() != Kind.SERVER_ERROR) {
                    throw e;
                }
            }
        }
        throw last;
    }

    private String exchange(String body, Duration remaining) {
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(remaining)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        CompletableFuture<HttpResponse<String>> pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> response;
        try {
            response = pending.get(remaining.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw count(new LlmException(Kind.TIMEOUT, "LLM call timed out", e));
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw count(new LlmException(Kind.UNAVAILABLE, "LLM call interrupted", e));
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) {
                throw count(new LlmException(Kind.TIMEOUT, "LLM call timed out", cause));
            }
            if (cause instanceof ConnectException || cause instanceof IOException) {
                throw count(new LlmException(Kind.UNAVAILABLE, "LLM endpoint unreachable", cause));
            }
            throw count(new LlmException(Kind.UNAVAILABLE, "LLM call failed", cause));
        }
        int status = response.statusCode();
        if (status == 429) {
            throw count(new LlmException(Kind.RATE_LIMITED, "LLM provider rate limit (429)"));
        }
        if (status >= 500) {
            throw count(new LlmException(Kind.SERVER_ERROR, "LLM provider error " + status));
        }
        if (status < 200 || status >= 300) {
            throw count(new LlmException(Kind.CLIENT_ERROR, "LLM provider rejected the request: " + status));
        }
        return response.body();
    }

    private AssistantTurn parse(String responseBody) {
        try {
            JsonNode message =
                    mapper.readTree(responseBody).path("choices").path(0).path("message");
            if (!message.isObject()) {
                throw count(new LlmException(Kind.INVALID_RESPONSE, "LLM response has no message"));
            }
            ObjectNode raw = ((ObjectNode) message).deepCopy();
            JsonNode content = raw.path("content");
            List<ToolCall> calls = new ArrayList<>();
            JsonNode toolCalls = raw.path("tool_calls");
            if (toolCalls.isArray()) {
                for (int i = 0; i < toolCalls.size(); i++) {
                    ObjectNode call = (ObjectNode) toolCalls.get(i);
                    String name = call.path("function").path("name").asString("");
                    if (name.isBlank()) {
                        throw count(new LlmException(Kind.INVALID_RESPONSE, "tool call without a name"));
                    }
                    String id = call.path("id").asString("");
                    if (id.isBlank()) {
                        id = "call_" + i;
                        call.put("id", id);
                    }
                    calls.add(new ToolCall(
                            id, name, call.path("function").path("arguments").asString("{}")));
                }
            }
            meters.counter("llm.calls", "provider", provider, "outcome", "success")
                    .increment();
            return new AssistantTurn(raw, content.isString() ? content.asString() : null, List.copyOf(calls));
        } catch (JacksonException | ClassCastException e) {
            throw count(new LlmException(Kind.INVALID_RESPONSE, "LLM response is not valid chat-completion JSON", e));
        }
    }

    private String body(List<JsonNode> messages, JsonNode tools) {
        ObjectNode root = mapper.createObjectNode();
        root.put("model", model);
        if (temperature != null) {
            root.put("temperature", temperature);
        }
        ArrayNode out = root.putArray("messages");
        for (JsonNode m : messages) {
            if (!toolMessageName && "tool".equals(m.path("role").asString(""))) {
                ObjectNode copy = ((ObjectNode) m).deepCopy();
                copy.remove("name");
                out.add(copy);
            } else {
                out.add(m);
            }
        }
        root.set("tools", tools);
        root.put("tool_choice", "auto");
        return mapper.writeValueAsString(root);
    }

    private LlmException count(LlmException e) {
        meters.counter("llm.calls", "provider", provider, "outcome", e.kind().label())
                .increment();
        return e;
    }
}
