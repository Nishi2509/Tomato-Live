package com.tomatolive.support.ask;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import com.tomatolive.shared.security.Role;
import io.restassured.RestAssured;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** POST /api/support/ask with no LLM configured (the default): deterministic answers over real data. */
class AskEndpointTests extends AskIntegrationBase {

    @Test
    void whereIsMyOrderAnswersFromTheRealStatus() {
        UUID id = order(customer, "READY", "PAID", 20, 10, null);

        asCustomer()
                .body(Map.of("question", "Where is my order?", "order_id", id))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("order_id", equalTo(id.toString()))
                .body("status", equalTo("READY"))
                .body("delay_reason", equalTo("NOT_LATE"))
                .body("provider", equalTo("none"))
                .body("fallback", equalTo(false))
                .body("tools_used", hasItems("get_order", "get_eta", "classify_delay"))
                .body("answer", containsString("Your order is READY"));
    }

    @Test
    void whyIsItLateGivesTheClassifiedReason() {
        UUID id = order(customer, "READY", "PAID", 20, -1, null);
        expiredOffer(id, 1);
        expiredOffer(id, 2);

        asCustomer()
                .body(Map.of("question", "Why is my order late?", "order_id", id))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("status", equalTo("READY"))
                .body("delay_reason", equalTo("OFFER_TIMEOUTS"))
                .body("answer", containsString("did not respond in time"))
                .body("fallback", equalTo(false));
    }

    @Test
    void withoutAnOrderIdTheNewestActiveOrderIsUsed() {
        order(customer, "DELIVERED", "PAID", 90, -60, rider);
        UUID active = order(customer, "ACCEPTED", "PAID", 5, 20, null);

        asCustomer()
                .body(Map.of("question", "status?"))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("order_id", equalTo(active.toString()))
                .body("status", equalTo("ACCEPTED"));
    }

    @Test
    void aCustomerWithoutOrdersIsToldSo() {
        asCustomer()
                .body(Map.of("question", "where is my order"))
                .post("/api/support/ask")
                .then()
                .statusCode(200)
                .body("order_id", nullValue())
                .body("status", nullValue())
                .body("tools_used", empty())
                .body("answer", containsString("no orders"));
    }

    @Test
    void anotherCustomersOrderIsForbiddenAndAnUnknownOrderIsNotFound() {
        UUID foreign = order(newCustomer(), "READY", "PAID", 20, 10, null);

        asCustomer()
                .body(Map.of("question", "where is it", "order_id", foreign))
                .post("/api/support/ask")
                .then()
                .statusCode(403)
                .body("answer", nullValue())
                .body(not(containsString("READY")));
        asCustomer()
                .body(Map.of("question", "where is it", "order_id", UUID.randomUUID()))
                .post("/api/support/ask")
                .then()
                .statusCode(404);
    }

    @Test
    void rolesAndAuthentication() {
        UUID id = order(customer, "READY", "PAID", 20, 10, null);
        Map<String, Object> body = Map.of("question", "where", "order_id", id);

        RestAssured.given()
                .contentType("application/json")
                .body(body)
                .post("/api/support/ask")
                .then()
                .statusCode(401);
        as(rider, Role.RIDER).body(body).post("/api/support/ask").then().statusCode(403);
        as(UUID.randomUUID(), Role.ADMIN)
                .body(body)
                .post("/api/support/ask")
                .then()
                .statusCode(200);
        as(UUID.randomUUID(), Role.ADMIN)
                .body(Map.of("question", "where"))
                .post("/api/support/ask")
                .then()
                .statusCode(400);
    }

    @Test
    void invalidBodiesAreRejected() {
        asCustomer()
                .body(Map.of("question", "  "))
                .post("/api/support/ask")
                .then()
                .statusCode(400);
        asCustomer().body("{}").post("/api/support/ask").then().statusCode(400);
        asCustomer()
                .body(Map.of("question", "x".repeat(501)))
                .post("/api/support/ask")
                .then()
                .statusCode(400);
        asCustomer()
                .body(Map.of("question", "where", "order_id", "not-a-uuid"))
                .post("/api/support/ask")
                .then()
                .statusCode(400);
    }

    @Test
    void theAskEndpointHasItsOwnSmallPerUserLimit() {
        UUID id = order(customer, "READY", "PAID", 20, 10, null);
        Map<String, Object> body = Map.of("question", "where", "order_id", id);

        // burst of 5, then 429 with a ProblemDetail
        for (int i = 0; i < 10; i++) {
            asCustomer().body(body).post("/api/support/ask").then().statusCode(200);
        }
        asCustomer().body(body).post("/api/support/ask").then().statusCode(429);
        // another customer has their own bucket
        UUID other = newCustomer();
        UUID otherOrder = order(other, "READY", "PAID", 20, 10, null);
        as(other, Role.CUSTOMER)
                .body(Map.of("question", "where", "order_id", otherOrder))
                .post("/api/support/ask")
                .then()
                .statusCode(200);
    }
}
