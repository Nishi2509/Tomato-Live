package com.tomatolive.support.ask;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The whole path with an LLM configured, pointing at a local stub that speaks the OpenAI
 * chat-completions format with tool calls. No real provider is contacted and no real key is used.
 */
class AskEndpointLlmTests extends AskIntegrationBase {

    static final StubLlmServer STUB = new StubLlmServer();
    static final JsonMapper MAPPER = JsonMapper.builder().build();

    @DynamicPropertySource
    static void llm(DynamicPropertyRegistry registry) {
        registry.add("app.llm.provider", () -> "gemini");
        registry.add("app.llm.gemini-api-key", () -> "stub-key-not-a-secret");
        registry.add("app.llm.gemini-base-url", STUB::baseUrl);
        registry.add("app.llm.call-timeout", () -> "PT1S");
        registry.add("app.llm.total-timeout", () -> "PT2S");
    }

    @AfterAll
    static void closeStub() {
        STUB.close();
    }

    @BeforeEach
    void resetStub() {
        STUB.requests.clear();
    }

    /** A model that calls get_order and classify_delay first, then answers with {@code finalAnswer}. */
    private static void model(String finalAnswer) {
        AtomicInteger turn = new AtomicInteger();
        STUB.handler = request -> {
            boolean toolResultsSeen = request.body().contains("\"role\":\"tool\"");
            if (!toolResultsSeen) {
                return StubLlmServer.Reply.ok(
                        StubLlmServer.toolCall("call-" + turn.incrementAndGet(), "get_order", "{}", null));
            }
            return StubLlmServer.Reply.ok(StubLlmServer.text(finalAnswer));
        };
    }

    @Test
    void aGroundedAnswerFromTheLlmIsPassedThrough() {
        UUID id = order(customer, "READY", "PAID", 20, 10, null);
        model("Your order is ready and waiting for a rider to pick it up.");

        asCustomer()
                .body(Map.of("question", "Where is my order?", "order_id", id))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("answer", equalTo("Your order is ready and waiting for a rider to pick it up."))
                .body("provider", equalTo("gemini"))
                .body("fallback", equalTo(false))
                .body("status", equalTo("READY"))
                .body("tools_used", hasItem("get_order"));
        // the tool result the model saw came from the database, not from the question
        String lastRequest = STUB.requests.get(STUB.requests.size() - 1).body();
        org.assertj.core.api.Assertions.assertThat(lastRequest)
                .contains("READY")
                .contains(id.toString());
        org.assertj.core.api.Assertions.assertThat(STUB.requests.get(0).authorization())
                .isEqualTo("Bearer stub-key-not-a-secret");
    }

    @Test
    void aHallucinatedDeliveredFallsBackToTheTemplateWithTheRealStatus() {
        UUID id = order(customer, "READY", "PAID", 20, 10, null);
        model("Good news! Your order has been delivered.");

        asCustomer()
                .body(Map.of("question", "Where is my order?", "order_id", id))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("fallback", equalTo(true))
                .body("status", equalTo("READY"))
                .body("answer", containsString("Your order is READY"))
                .body("answer", not(containsString("delivered")));
    }

    @Test
    void aProviderErrorNeverBecomesA5xx() {
        UUID id = order(customer, "READY", "PAID", 20, 10, null);
        STUB.handler = r -> new StubLlmServer.Reply(500, "{\"error\":\"down\"}");

        asCustomer()
                .body(Map.of("question", "Where is my order?", "order_id", id))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("fallback", equalTo(true))
                .body("status", equalTo("READY"));

        STUB.handler = r -> new StubLlmServer.Reply(429, "{}");
        asCustomer()
                .body(Map.of("question", "Where is my order?", "order_id", id))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("fallback", equalTo(true));
    }

    @Test
    void aHangingProviderTimesOutAndFallsBack() {
        UUID id = order(customer, "READY", "PAID", 20, 10, null);
        STUB.handler = STUB.hang();

        asCustomer()
                .body(Map.of("question", "Where is my order?", "order_id", id))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("fallback", equalTo(true))
                .body("status", equalTo("READY"));
    }
}
