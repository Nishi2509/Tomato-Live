package com.tomatolive.qa;

import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** REQ-008 AC-008.4 black-box: no LLM configured (the default), the support answer is deterministic and grounded. */
class AskNoLlmQaTests extends QaSupport {

    private Response ask(Actor who, String question, String orderId) {
        return as(who.token())
                .body(Map.of("question", question, "order_id", orderId))
                .post("/api/support/ask");
    }

    @Test
    void whereAndWhyAnswersAreDeterministicAndMatchTheOrder() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);

        Response where = ask(customer, "Where is my order?", id);
        where.then().statusCode(200);
        System.out.println("QA ask (none) where: " + where.asString());
        assertThat(where.jsonPath().getMap("$").keySet())
                .containsExactlyInAnyOrder(
                        "answer",
                        "order_id",
                        "status",
                        "eta_minutes",
                        "delay_reason",
                        "tools_used",
                        "provider",
                        "fallback");
        assertThat((String) where.path("status")).isEqualTo("PLACED");
        assertThat((String) where.path("answer")).containsIgnoringCase("PLACED");
        assertThat(where.jsonPath().getList("tools_used", String.class)).contains("get_order");
        String first = where.path("answer");
        assertThat((String) ask(customer, "Where is my order?", id).path("answer"))
                .as("same data, same question: same answer")
                .isEqualTo(first);

        // the same data walks the status forward and the answer follows it
        pay(id).then().statusCode(200);
        status(restaurant, id, "ACCEPTED").then().statusCode(200);
        ready(restaurant, id).then().statusCode(200);
        Response ready = ask(customer, "Where is my order?", id);
        assertThat((String) ready.path("status")).isEqualTo("READY");
        assertThat((String) ready.path("answer")).containsIgnoringCase("READY");
        assertThat((String) ready.path("answer")).doesNotContainIgnoringCase("delivered");

        // late: unpaid and 15 minutes old
        freshWorld(1, 1, 1, 2);
        Actor c2 = actors.customers().get(0);
        String late = placeOk(c2, actors.restaurants().get(0));
        jdbc.sql("UPDATE orders SET placed_at = now() - interval '15 minutes' WHERE id = :id")
                .param("id", UUID.fromString(late))
                .update();
        Response why = ask(c2, "Why is my order late?", late);
        why.then().statusCode(200);
        System.out.println("QA ask (none) why: " + why.asString());
        assertThat((String) why.path("delay_reason")).isEqualTo("PAYMENT_PENDING");
        assertThat((String) why.path("answer")).containsIgnoringCase("payment");
        assertThat(why.jsonPath().getList("tools_used", String.class)).contains("classify_delay");

        // an on-time order is not blamed
        String fresh = placeOk(c2, actors.restaurants().get(0));
        Response ontime = ask(c2, "Why is my order late?", fresh);
        assertThat((String) ontime.path("delay_reason")).isEqualTo("NOT_LATE");

        // a delivered order is never described as anything else
        List<Actor> riders = actors.riders();
        assertThat(riders).isNotEmpty();
    }

    @Test
    void aDeliveredAndACancelledOrderAreDescribedAsSuch() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        String id = acceptedOrder(customer, restaurant);
        double[] p = pickupOf(id);
        ping(rider, northOf(p[0], 100), p[1]).then().statusCode(202);
        ready(restaurant, id).then().statusCode(200);
        String offer = awaitOfferFor(rider, id, java.time.Duration.ofSeconds(10));
        accept(rider, offer).then().statusCode(200);
        status(rider, id, "PICKED_UP").then().statusCode(200);
        Response picked = ask(customer, "Where is my order?", id);
        assertThat((String) picked.path("status")).isEqualTo("PICKED_UP");
        assertThat(picked.<String>path("answer").toLowerCase()).doesNotContain("being prepared");
        status(rider, id, "DELIVERED").then().statusCode(200);
        Response delivered = ask(customer, "Where is my order?", id);
        assertThat((String) delivered.path("status")).isEqualTo("DELIVERED");
        assertThat((String) delivered.path("answer")).containsIgnoringCase("deliver");
        assertThat((String) delivered.path("delay_reason")).isEqualTo("NOT_LATE");

        String cancelled = placeOk(customer, restaurant);
        status(customer, cancelled, "CANCELLED").then().statusCode(200);
        Response c = ask(customer, "Where is my order?", cancelled);
        assertThat((String) c.path("status")).isEqualTo("CANCELLED");
        assertThat((String) c.path("answer")).containsIgnoringCase("cancel");
    }
}
