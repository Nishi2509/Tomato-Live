package com.tomatolive.support.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.support.ask.LlmClient.AssistantTurn;
import com.tomatolive.support.ask.LlmException.Kind;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The adapter against a local stub: wire format, raw message echo, retries, timeouts and the outcome metric. */
class OpenAiCompatibleChatClientTests {

    private static final Duration LONG = Duration.ofSeconds(5);

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private StubLlmServer server;

    @BeforeEach
    void start() {
        server = new StubLlmServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private OpenAiCompatibleChatClient client(String provider, boolean toolName) {
        return client(provider, toolName, null);
    }

    private OpenAiCompatibleChatClient client(String provider, boolean toolName, Double temperature) {
        return new OpenAiCompatibleChatClient(
                provider,
                server.baseUrl() + "/",
                "test-key",
                "test-model",
                toolName,
                temperature,
                Duration.ofSeconds(2),
                mapper,
                meters);
    }

    private List<JsonNode> user(String text) {
        return List.of(mapper.readTree("{\"role\":\"user\",\"content\":\"" + text + "\"}"));
    }

    private double calls(String provider, String outcome) {
        var c = meters.find("llm.calls")
                .tag("provider", provider)
                .tag("outcome", outcome)
                .counter();
        return c == null ? 0 : c.count();
    }

    @Test
    void sendsAnOpenAiChatCompletionRequestAndReadsTheText() {
        server.handler = r -> StubLlmServer.Reply.ok(StubLlmServer.text("Hello"));

        AssistantTurn turn = client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), LONG);

        assertThat(turn.content()).isEqualTo("Hello");
        assertThat(turn.toolCalls()).isEmpty();
        var request = server.requests.get(0);
        assertThat(request.path()).isEqualTo("/v1/chat/completions");
        assertThat(request.authorization()).isEqualTo("Bearer test-key");
        JsonNode body = mapper.readTree(request.body());
        assertThat(body.get("model").asString()).isEqualTo("test-model");
        assertThat(body.get("tool_choice").asString()).isEqualTo("auto");
        assertThat(body.has("temperature")).isFalse();
        assertThat(body.get("messages").get(0).get("role").asString()).isEqualTo("user");
        assertThat(body.get("tools")).hasSize(6);
        assertThat(body.get("tools").get(0).get("function").get("name").asString())
                .isEqualTo("get_order");
        assertThat(calls("gemini", "success")).isEqualTo(1);
    }

    @Test
    void aConfiguredTemperatureIsSent() {
        server.handler = r -> StubLlmServer.Reply.ok(StubLlmServer.text("Hello"));

        client("gemini", true, 0.3).chat(user("hi"), AskTools.definitions(mapper), LONG);

        assertThat(mapper.readTree(server.requests.get(0).body())
                        .get("temperature")
                        .asDouble())
                .isEqualTo(0.3);
    }

    @Test
    void toolsWithoutArgumentsHaveNoParametersAndNoToolHasEmptyProperties() {
        server.handler = r -> StubLlmServer.Reply.ok(StubLlmServer.text("Hello"));

        client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), LONG);

        JsonNode tools = mapper.readTree(server.requests.get(0).body()).get("tools");
        for (JsonNode t : tools) {
            JsonNode fn = t.get("function");
            if ("list_my_active_orders".equals(fn.get("name").asString())) {
                assertThat(fn.has("parameters")).isFalse();
            } else {
                assertThat(fn.get("parameters").get("properties")).isNotEmpty();
            }
        }
        assertThat(mapper.writeValueAsString(tools)).doesNotContain("\"properties\":{}");
    }

    @Test
    void toolCallsAreParsedAndTheRawAssistantMessageKeepsItsThoughtSignature() {
        String signature = "\"extra_content\":{\"google\":{\"thought_signature\":\"sig-123\"}}";
        server.handler = r -> StubLlmServer.Reply.ok(
                StubLlmServer.toolCall("call-9", "get_order", "{\"order_id\":\"x\"}", signature));
        OpenAiCompatibleChatClient client = client("gemini", true);

        AssistantTurn turn = client.chat(user("where"), AskTools.definitions(mapper), LONG);

        assertThat(turn.content()).isNull();
        assertThat(turn.toolCalls()).hasSize(1);
        assertThat(turn.toolCalls().get(0).id()).isEqualTo("call-9");
        assertThat(turn.toolCalls().get(0).name()).isEqualTo("get_order");
        assertThat(turn.toolCalls().get(0).arguments()).isEqualTo("{\"order_id\":\"x\"}");

        // the next request echoes the raw message, signature included
        server.handler = r -> StubLlmServer.Reply.ok(StubLlmServer.text("done"));
        var tool = mapper.readTree(
                "{\"role\":\"tool\",\"tool_call_id\":\"call-9\",\"name\":\"get_order\",\"content\":\"{}\"}");
        client.chat(List.of(user("where").get(0), turn.message(), tool), AskTools.definitions(mapper), LONG);
        JsonNode echoed = mapper.readTree(server.requests.get(1).body()).get("messages");
        assertThat(echoed.get(1)
                        .get("tool_calls")
                        .get(0)
                        .get("extra_content")
                        .get("google")
                        .get("thought_signature")
                        .asString())
                .isEqualTo("sig-123");
        assertThat(echoed.get(2).get("name").asString()).isEqualTo("get_order");
    }

    @Test
    void groqDoesNotGetTheNameFieldOnToolMessages() {
        server.handler = r -> StubLlmServer.Reply.ok(StubLlmServer.text("ok"));
        var tool =
                mapper.readTree("{\"role\":\"tool\",\"tool_call_id\":\"c\",\"name\":\"get_order\",\"content\":\"{}\"}");

        client("groq", false).chat(List.of(tool), AskTools.definitions(mapper), LONG);

        JsonNode sent =
                mapper.readTree(server.requests.get(0).body()).get("messages").get(0);
        assertThat(sent.has("name")).isFalse();
        assertThat(sent.get("tool_call_id").asString()).isEqualTo("c");
    }

    @Test
    void aToolCallWithoutAnIdGetsOne() {
        server.handler = r -> StubLlmServer.Reply.ok(StubLlmServer.toolCall(null, "get_eta", "{}", null));

        AssistantTurn turn = client("gemini", true).chat(user("eta"), AskTools.definitions(mapper), LONG);

        assertThat(turn.toolCalls().get(0).id()).isEqualTo("call_0");
        assertThat(turn.message().get("tool_calls").get(0).get("id").asString()).isEqualTo("call_0");
    }

    @Test
    void a429IsNotRetriedAndIsCounted() {
        server.handler = r -> new StubLlmServer.Reply(429, "{\"error\":\"slow down\"}");

        assertThatThrownBy(() -> client("groq", false).chat(user("hi"), AskTools.definitions(mapper), LONG))
                .isInstanceOfSatisfying(
                        LlmException.class, e -> assertThat(e.kind()).isEqualTo(Kind.RATE_LIMITED));
        assertThat(server.requests).hasSize(1);
        assertThat(calls("groq", "rate_limited")).isEqualTo(1);
    }

    @Test
    void a5xxIsRetriedOnceAndRecovers() {
        var answers = new java.util.concurrent.atomic.AtomicInteger();
        server.handler = r -> answers.getAndIncrement() == 0
                ? new StubLlmServer.Reply(503, "{}")
                : StubLlmServer.Reply.ok(StubLlmServer.text("back"));

        AssistantTurn turn = client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), LONG);

        assertThat(turn.content()).isEqualTo("back");
        assertThat(server.requests).hasSize(2);
        assertThat(calls("gemini", "server_error")).isEqualTo(1);
        assertThat(calls("gemini", "success")).isEqualTo(1);
    }

    @Test
    void a5xxTwiceFailsAndBothAttemptsAreCounted() {
        server.handler = r -> new StubLlmServer.Reply(500, "{}");

        assertThatThrownBy(() -> client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), LONG))
                .isInstanceOfSatisfying(
                        LlmException.class, e -> assertThat(e.kind()).isEqualTo(Kind.SERVER_ERROR));
        assertThat(server.requests).hasSize(2);
        assertThat(calls("gemini", "server_error")).isEqualTo(2);
    }

    @Test
    void aSlowProviderTimesOutAndIsCounted() {
        server.handler = server.hang();

        assertThatThrownBy(() ->
                        client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), Duration.ofMillis(300)))
                .isInstanceOfSatisfying(
                        LlmException.class, e -> assertThat(e.kind()).isEqualTo(Kind.TIMEOUT));
        assertThat(calls("gemini", "timeout")).isEqualTo(1);
    }

    @Test
    void otherClientErrorsAndGarbageAreErrorsNotCrashes() {
        server.handler = r -> new StubLlmServer.Reply(401, "{\"error\":\"bad key\"}");
        assertThatThrownBy(() -> client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), LONG))
                .isInstanceOfSatisfying(
                        LlmException.class, e -> assertThat(e.kind()).isEqualTo(Kind.CLIENT_ERROR));
        assertThat(server.requests).hasSize(1);

        server.handler = r -> StubLlmServer.Reply.ok("this is not json");
        assertThatThrownBy(() -> client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), LONG))
                .isInstanceOfSatisfying(
                        LlmException.class, e -> assertThat(e.kind()).isEqualTo(Kind.INVALID_RESPONSE));

        server.handler = r -> StubLlmServer.Reply.ok("{\"choices\":[]}");
        assertThatThrownBy(() -> client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), LONG))
                .isInstanceOfSatisfying(
                        LlmException.class, e -> assertThat(e.kind()).isEqualTo(Kind.INVALID_RESPONSE));
    }

    @Test
    void anUnreachableProviderIsUnavailable() {
        OpenAiCompatibleChatClient client = client("groq", false);
        server.close();

        assertThatThrownBy(() -> client.chat(user("hi"), AskTools.definitions(mapper), LONG))
                .isInstanceOfSatisfying(
                        LlmException.class, e -> assertThat(e.kind()).isEqualTo(Kind.UNAVAILABLE));
        assertThat(calls("groq", "unavailable")).isEqualTo(1);
    }

    @Test
    void theApiKeyIsNeverPartOfAnErrorMessage() {
        server.handler = r -> new StubLlmServer.Reply(401, "{}");

        assertThatThrownBy(() -> client("gemini", true).chat(user("hi"), AskTools.definitions(mapper), LONG))
                .hasMessageNotContaining("test-key");
    }
}
