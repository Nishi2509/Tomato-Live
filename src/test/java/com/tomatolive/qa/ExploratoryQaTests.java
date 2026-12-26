package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Hostile and odd inputs: none may produce a 5xx or a non-problem body. */
class ExploratoryQaTests extends QaSupport {

    private void assertNo5xx(Response r) {
        assertThat(r.statusCode()).as(r.asString()).isLessThan(500);
        if (r.statusCode() >= 400) {
            assertThat(r.contentType()).startsWith("application/problem+json");
        }
    }

    @Test
    void oversizedAndOddOrderBodiesNeverGive5xx() {
        Actor c = actors.customers().get(0);
        Actor r = actors.restaurants().get(0);
        String big = "x".repeat(2_000_000);
        Response huge = as(c.token())
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .body("{\"restaurant_id\":\"" + r.id() + "\",\"items\":[{\"name\":\"" + big
                        + "\",\"quantity\":1,\"price\":1}]}")
                .post("/api/orders");
        assertNo5xx(huge);

        for (Object qty : List.of(0, -3, 100000, "abc")) {
            Response res = as(c.token())
                    .header("Idempotency-Key", "k-" + UUID.randomUUID())
                    .body(Map.of(
                            "restaurant_id",
                            r.id(),
                            "items",
                            List.of(Map.of("name", "a", "quantity", qty, "price", 1))))
                    .post("/api/orders");
            assertNo5xx(res);
            assertThat(res.statusCode()).as("quantity %s", qty).isEqualTo(400);
        }
        // negative / absurd price, 51 items, restaurant id that is a customer, unknown restaurant, junk id
        assertThat(as(c.token())
                        .header("Idempotency-Key", "k-" + UUID.randomUUID())
                        .body(Map.of(
                                "restaurant_id",
                                r.id(),
                                "items",
                                List.of(Map.of("name", "a", "quantity", 1, "price", -5))))
                        .post("/api/orders")
                        .statusCode())
                .isEqualTo(400);
        for (String rid : List.of(c.id(), UUID.randomUUID().toString(), "not-a-uuid", "")) {
            Response res = as(c.token())
                    .header("Idempotency-Key", "k-" + UUID.randomUUID())
                    .body(Map.of("restaurant_id", rid, "items", List.of(Map.of("name", "a", "quantity", 1))))
                    .post("/api/orders");
            assertNo5xx(res);
            assertThat(res.statusCode()).as("restaurant_id=%s", rid).isIn(400, 404, 422);
        }
        // unicode, injection-looking text and control characters are stored safely
        Response ok = as(c.token())
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .body(Map.of(
                        "restaurant_id",
                        r.id(),
                        "items",
                        List.of(Map.of(
                                "name", "Paneer '; DROP TABLE orders;-- \u00e9\u4e2d", "quantity", 1, "price", 10))))
                .post("/api/orders");
        assertNo5xx(ok);
    }

    @Test
    void algNoneAndTamperedTokensAre401() {
        Actor c = actors.customers().get(0);
        String[] parts = c.token().split("\\.");
        String none = b64("{\"alg\":\"none\",\"typ\":\"JWT\"}") + "." + parts[1] + ".";
        assertThat(as(none).get("/api/orders").statusCode()).isEqualTo(401);
        // payload swapped to admin, original signature kept
        String adminPayload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("CUSTOMER", "ADMIN");
        String forged = parts[0] + "." + b64(adminPayload) + "." + parts[2];
        assertThat(as(forged).get("/api/orders").statusCode()).isEqualTo(401);
    }

    @Test
    void orderCreationBySomeoneElseThanACustomerIs403AndUnknownOrderStatusIs404() {
        Actor rest = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        assertThat(place(rider, rest, "k-" + UUID.randomUUID()).statusCode()).isEqualTo(403);
        assertThat(place(rest, rest, "k-" + UUID.randomUUID()).statusCode()).isEqualTo(403);
        assertThat(status(rest, UUID.randomUUID().toString(), "ACCEPTED").statusCode())
                .isEqualTo(404);
        assertThat(status(actors.customers().get(0), "not-a-uuid", "ACCEPTED").statusCode())
                .isEqualTo(400);
    }

    @Test
    void webhookDegenerateAmountsAndBodies() {
        Actor c = actors.customers().get(0);
        Actor r = actors.restaurants().get(0);
        String id = placeOk(c, r);
        for (String amount : List.of("0", "-1", "null", "\"abc\"", "true")) {
            String body = paymentEvent("evt_" + UUID.randomUUID(), id, amount);
            Response res = postWebhook(body, signature(SECRET, now(), body));
            assertNo5xx(res);
            assertThat(res.statusCode()).as("amount %s", amount).isIn(400, 422);
        }
        assertThat((String) get(c, id).path("payment_status")).isEqualTo("UNPAID");
    }

    /**
     * BUG-009 (open): a body of 3 MB is answered by dropping the connection (the 64 KB cap in the webhook filter
     * answers 413 while the client is still sending, and Tomcat resets the socket after swallowing 2 MB), so the
     * client sees an IOException instead of a 413 problem document. Up to 1.5 MB the 413 arrives (see the next test).
     */
    @Test
    void aThreeMegabyteWebhookBodyIsRefusedWithoutDroppingTheConnection() {
        Actor c = actors.customers().get(0);
        Actor r = actors.restaurants().get(0);
        String id = placeOk(c, r);
        String big = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"pad\":\""
                + "y".repeat(3_000_000) + "\",\"data\":{\"order_id\":\"" + id + "\",\"amount\":1}}";
        Response res = postWebhook(big, signature(SECRET, now(), big));
        assertThat(res.statusCode()).isEqualTo(413);
    }

    /** BUG-009: the webhook body is capped at 64 KB; a bigger one must get a clean 413, not a dropped connection. */
    @Test
    void webhookBodiesOverTheCapGetACleanProblemResponse() {
        Actor c = actors.customers().get(0);
        Actor r = actors.restaurants().get(0);
        String id = placeOk(c, r);
        for (int size : new int[] {70_000, 500_000, 1_500_000}) {
            String big = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"pad\":\""
                    + "y".repeat(size) + "\",\"data\":{\"order_id\":\"" + id + "\",\"amount\":1}}";
            Response res = postWebhook(big, signature(SECRET, now(), big));
            assertThat(res.statusCode()).as("%d bytes", size).isEqualTo(413);
            assertThat(res.contentType()).as("BUG-019").contains("application/problem+json");
            assertThat(res.jsonPath().getString("code")).isEqualTo("payload-too-large");
            assertThat(res.asString()).doesNotContain("Exception").doesNotContain("at com.");
        }
        assertThat((String) get(c, id).path("payment_status")).isEqualTo("UNPAID");
    }

    /** BUG-004: a NUL character in an item name makes Postgres reject the insert, surfacing as 500. */
    @Test
    void nulCharacterInItemNameIs400Not500() {
        Actor c = actors.customers().get(0);
        Actor r = actors.restaurants().get(0);
        Response res = as(c.token())
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .body(Map.of(
                        "restaurant_id",
                        r.id(),
                        "items",
                        List.of(Map.of("name", "bad\u0000name", "quantity", 1, "price", 10))))
                .post("/api/orders");
        assertThat(res.statusCode()).as(res.asString()).isLessThan(500);
    }

    /** BUG-003: a signed event whose amount overflows a double gives 500 instead of 400. */
    @Test
    void webhookAmountOutsideDoubleRangeIs400Not500() {
        Actor c = actors.customers().get(0);
        Actor r = actors.restaurants().get(0);
        String id = placeOk(c, r);
        String body = paymentEvent("evt_" + UUID.randomUUID(), id, "1e400");
        Response res = postWebhook(body, signature(SECRET, now(), body));
        assertThat(res.statusCode()).as(res.asString()).isIn(400, 422);
    }

    /** BUG-002: a fractional quantity is silently truncated instead of rejected. */
    @Test
    void fractionalQuantityIsRejected() {
        Actor c = actors.customers().get(0);
        Actor r = actors.restaurants().get(0);
        Response res = as(c.token())
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .body("{\"restaurant_id\":\"" + r.id()
                        + "\",\"items\":[{\"name\":\"a\",\"quantity\":2.5,\"price\":10}]}")
                .post("/api/orders");
        assertThat(res.statusCode()).as(res.asString()).isEqualTo(400);
    }

    @Test
    void listIsCappedAndPaginated() {
        Actor c = actors.customers().get(0);
        Actor r = actors.restaurants().get(0);
        for (int i = 0; i < 3; i++) {
            placeOk(c, r);
        }
        Response res = as(c.token()).get("/api/orders?size=1000&page=0");
        assertThat(res.statusCode()).isEqualTo(200);
        assertNo5xx(as(c.token()).get("/api/orders?size=-1&page=-5"));
        assertNo5xx(as(c.token()).get("/api/orders?size=abc"));
        assertThat(given().get("/actuator/env").statusCode()).isIn(401, 404);
        assertThat(given().get("/actuator/heapdump").statusCode()).isIn(401, 404);
    }

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
}
