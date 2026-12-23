package com.tomatolive.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.response.Response;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * QA black-box: the evaluator's M1/M2 flow, using only tokens from /api/eval/actors and a webhook
 * signed by the brief's algorithm (REQ-002, 003, 007, 009).
 */
class EvaluatorFlowQaTests extends QaSupport {

    @Test
    void evalHookShapeMatchesTheBriefExactly() {
        Actors a = evalActors(3, 2, 4, 2);
        assertThat(a.riders()).hasSize(3);
        assertThat(a.restaurants()).hasSize(2);
        assertThat(a.customers()).hasSize(4);
        // rider entries carry id, token and capacity
        Response raw = io.restassured.RestAssured.given()
                .contentType("application/json")
                .body(Map.of(
                        "riders", 1,
                        "restaurants", 1,
                        "customers", 1,
                        "near", Map.of("lat", 12.97, "lng", 77.59),
                        "rider_capacity", 2))
                .post("/api/eval/actors");
        assertThat(raw.jsonPath().getMap("riders[0]").keySet()).containsExactlyInAnyOrder("id", "token", "capacity");
        assertThat(raw.jsonPath().getMap("restaurants[0]").keySet()).containsExactlyInAnyOrder("id", "token");
        assertThat(raw.jsonPath().getMap("customers[0]").keySet()).containsExactlyInAnyOrder("id", "token");
        assertThat((Integer) raw.path("riders[0].capacity")).isEqualTo(2);
    }

    @Test
    void endToEndHappyPathWithOnlyEvalTokensAndABriefSignedWebhook() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String key = "qa-" + UUID.randomUUID();

        Response created = place(customer, restaurant, key);
        created.then()
                .statusCode(201)
                .body("id", notNullValue())
                .body("status", equalTo("PLACED"))
                .body("total", greaterThan(0f));
        String id = created.path("id");
        double total = ((Number) created.path("total")).doubleValue();

        // unpaid: restaurant cannot accept (409), state unchanged
        status(restaurant, id, "ACCEPTED").then().statusCode(409);
        get(customer, id).then().statusCode(200).body("status", equalTo("PLACED"));

        // webhook exactly as in the brief: raw body, header t=<unix>,v1=<hex>
        String body = paymentEvent("evt_" + UUID.randomUUID(), id, total);
        postWebhook(body, signature(SECRET, now(), body)).then().statusCode(200);
        get(customer, id)
                .then()
                .statusCode(200)
                .body("id", equalTo(id))
                .body("status", equalTo("PLACED"))
                .body("total", notNullValue());

        status(restaurant, id, "ACCEPTED")
                .then()
                .statusCode(200)
                .body("id", equalTo(id))
                .body("status", equalTo("ACCEPTED"))
                .body("total", notNullValue());
        get(customer, id)
                .then()
                .statusCode(200)
                .body("status", equalTo("ACCEPTED"))
                .body("id", equalTo(id));

        status(restaurant, id, "READY").then().statusCode(200).body("status", equalTo("READY"));
        get(customer, id)
                .then()
                .statusCode(200)
                .body("status", equalTo("READY"))
                .body("total", notNullValue());
        // the restaurant and an admin-less eval run can read it too
        get(restaurant, id).then().statusCode(200).body("status", equalTo("READY"));
    }

    @Test
    void createdOrderCanBeCarriedToDeliveredAndThenTerminalMovesAre409() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        String id = placeOk(customer, restaurant);
        assertThat(pay(id).statusCode()).isEqualTo(200);
        status(restaurant, id, "ACCEPTED").then().statusCode(200);
        status(restaurant, id, "READY").then().statusCode(200);

        // the assigned rider (assignment faked until dispatch exists)
        status(rider, id, "PICKED_UP").then().statusCode(anyOf(403, 404, 409));
        assertThat(statusOf(id)).isEqualTo("READY");
        assignRiderDirectly(id, rider);
        status(rider, id, "PICKED_UP").then().statusCode(200).body("status", equalTo("PICKED_UP"));
        status(rider, id, "DELIVERED").then().statusCode(200).body("status", equalTo("DELIVERED"));

        for (String target : List.of("PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED")) {
            status(restaurant, id, target).then().statusCode(anyOf(403, 409));
            status(rider, id, target).then().statusCode(anyOf(403, 409));
        }
        assertThat(statusOf(id)).isEqualTo("DELIVERED");
    }

    @Test
    void illegalTransitionsAreRejectedAndStateIsUnchanged() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);

        // skipping from PLACED
        for (String target : List.of("READY", "PICKED_UP", "DELIVERED", "PLACED")) {
            status(restaurant, id, target).then().statusCode(anyOf(403, 409));
            assertThat(statusOf(id)).as("after PLACED -> %s", target).isEqualTo("PLACED");
        }
        pay(id).then().statusCode(200);
        status(restaurant, id, "ACCEPTED").then().statusCode(200);
        // same -> same, backwards, skipping
        status(restaurant, id, "ACCEPTED").then().statusCode(409);
        status(restaurant, id, "PLACED").then().statusCode(409);
        status(restaurant, id, "PICKED_UP").then().statusCode(anyOf(403, 409));
        status(restaurant, id, "DELIVERED").then().statusCode(anyOf(403, 409));
        assertThat(statusOf(id)).isEqualTo("ACCEPTED");

        status(restaurant, id, "READY").then().statusCode(200);
        status(restaurant, id, "ACCEPTED").then().statusCode(409);
        status(restaurant, id, "READY").then().statusCode(409);
        assertThat(statusOf(id)).isEqualTo("READY");
    }

    @Test
    void wrongRolesAndNonOwnersAreRefusedWithoutChangingState() {
        Actor customer = actors.customers().get(0);
        Actor otherCustomer = actors.customers().get(1);
        Actor restaurant = actors.restaurants().get(0);
        Actor otherRestaurant = actors.restaurants().get(1);
        Actor rider = actors.riders().get(0);
        String id = placeOk(customer, restaurant);
        pay(id).then().statusCode(200);

        status(customer, id, "ACCEPTED").then().statusCode(403);
        status(rider, id, "ACCEPTED").then().statusCode(anyOf(403, 404));
        status(otherRestaurant, id, "ACCEPTED").then().statusCode(anyOf(403, 404));
        status(otherCustomer, id, "CANCELLED").then().statusCode(anyOf(403, 404));
        assertThat(statusOf(id)).isEqualTo("PLACED");

        // a foreign customer must not read the order
        get(otherCustomer, id).then().statusCode(anyOf(403, 404));
        get(otherRestaurant, id).then().statusCode(anyOf(403, 404));

        status(restaurant, id, "ACCEPTED").then().statusCode(200);
        status(restaurant, id, "READY").then().statusCode(200);
        status(customer, id, "CANCELLED").then().statusCode(anyOf(403, 409));
        status(customer, id, "PICKED_UP").then().statusCode(anyOf(403, 409));
        assertThat(statusOf(id)).isEqualTo("READY");
    }

    @Test
    void cancellationRulesAndTerminalCancelled() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);
        status(customer, id, "CANCELLED").then().statusCode(200).body("status", equalTo("CANCELLED"));
        for (String target : List.of("PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED")) {
            status(restaurant, id, target).then().statusCode(anyOf(403, 409));
        }
        // paying a cancelled order must not resurrect it
        pay(id);
        assertThat(statusOf(id)).isEqualTo("CANCELLED");
        status(restaurant, id, "ACCEPTED").then().statusCode(409);
        assertThat(statusOf(id)).isEqualTo("CANCELLED");

        // customer cannot cancel after the restaurant accepted
        String id2 = placeOk(customer, restaurant);
        pay(id2).then().statusCode(200);
        status(restaurant, id2, "ACCEPTED").then().statusCode(200);
        status(customer, id2, "CANCELLED").then().statusCode(anyOf(403, 409));
        assertThat(statusOf(id2)).isEqualTo("ACCEPTED");
        status(restaurant, id2, "CANCELLED").then().statusCode(200);
    }

    @Test
    void idempotentReplayReturnsTheSameOrderAndADifferentBodyIs422() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String key = "qa-" + UUID.randomUUID();
        Map<String, Object> sameBody = plainBody(restaurant);
        Response first = as(customer.token())
                .header("Idempotency-Key", key)
                .body(sameBody)
                .post("/api/orders");
        Response second = as(customer.token())
                .header("Idempotency-Key", key)
                .body(sameBody)
                .post("/api/orders");
        first.then().statusCode(201);
        second.then().statusCode(201);
        assertThat((String) second.path("id")).isEqualTo(first.path("id"));
        assertThat(second.path("total").toString())
                .isEqualTo(first.path("total").toString());

        Response different = as(customer.token())
                .header("Idempotency-Key", key)
                .body(Map.of(
                        "restaurant_id",
                        restaurant.id(),
                        "items",
                        List.of(Map.of("item_id", UUID.randomUUID().toString(), "quantity", 5, "price", 10))))
                .post("/api/orders");
        different.then().statusCode(anyOf(409, 422));
        assertThat(different.contentType()).startsWith("application/problem+json");

        // no key at all
        as(customer.token())
                .body(plainBody(restaurant))
                .post("/api/orders")
                .then()
                .statusCode(400);
        // one order only for the repeated key
        int orders = jdbc.sql("SELECT count(*) FROM orders WHERE customer_id = :c")
                .param("c", UUID.fromString(customer.id()))
                .query(Integer.class)
                .single();
        // other tests may add orders for other customers only (each test has fresh eval customers)
        assertThat(orders).isEqualTo(1);
    }

    @Test
    void totalIsComputedServerSideAndClientTotalIsIgnored() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Response r = as(customer.token())
                .header("Idempotency-Key", "qa-" + UUID.randomUUID())
                .body(Map.of(
                        "restaurant_id",
                        restaurant.id(),
                        "total",
                        1,
                        "items",
                        List.of(Map.of("item_id", UUID.randomUUID().toString(), "quantity", 2, "price", 150))))
                .post("/api/orders");
        r.then().statusCode(201);
        assertThat(((Number) r.path("total")).doubleValue()).isEqualTo(300.0);
    }

    @Test
    void webhookForgedReplayedStaleAndMalformedAreRejected() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);
        double total = totalOf(id);
        String evt = "evt_" + UUID.randomUUID();
        String body = paymentEvent(evt, id, total);

        // forged
        postWebhook(body, signature("whsec_wrong", now(), body)).then().statusCode(anyOf(400, 401));
        // tampered body (amount changed after signing)
        postWebhook(body.replace(String.valueOf(total), "1.0"), signature(SECRET, now(), body))
                .then()
                .statusCode(anyOf(400, 401));
        // stale timestamp (10 minutes old) with a valid HMAC for that timestamp
        postWebhook(body, signature(SECRET, now() - 600, body)).then().statusCode(401);
        // missing / malformed header
        postWebhook(body, null).then().statusCode(anyOf(400, 401));
        postWebhook(body, "garbage").then().statusCode(anyOf(400, 401));
        postWebhook(body, "v1=" + hmacHex(SECRET, now(), body)).then().statusCode(anyOf(400, 401));
        assertThat((String) get(customer, id).path("payment_status")).isEqualTo("UNPAID");

        // genuine
        postWebhook(body, signature(SECRET, now(), body)).then().statusCode(200);
        assertThat((String) get(customer, id).path("payment_status")).isEqualTo("PAID");
        // replay of the same event, validly re-signed: rejected, not processed again (ADR-0013: 409)
        postWebhook(body, signature(SECRET, now(), body)).then().statusCode(409);
        // identical bytes and identical header
        String header = signature(SECRET, now(), body);
        postWebhook(body, header).then().statusCode(409);
    }

    @Test
    void webhookAmountVariantsTheEvaluatorMightSend() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        // major units as an integer-valued number, major units as double, paise as integer
        String a = placeOk(customer, restaurant);
        double total = totalOf(a);
        String bodyA = paymentEvent("evt_" + UUID.randomUUID(), a, (long) total);
        postWebhook(bodyA, signature(SECRET, now(), bodyA)).then().statusCode(200);

        String b = placeOk(customer, restaurant);
        String bodyB = paymentEvent("evt_" + UUID.randomUUID(), b, (long) (totalOf(b) * 100));
        postWebhook(bodyB, signature(SECRET, now(), bodyB)).then().statusCode(200);

        String c = placeOk(customer, restaurant);
        String bodyC = paymentEvent("evt_" + UUID.randomUUID(), c, "\"" + String.format("%.2f", totalOf(c)) + "\"");
        postWebhook(bodyC, signature(SECRET, now(), bodyC)).then().statusCode(200);
    }

    @Test
    void webhookHeaderAndContentTypeLeniency() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);
        String body = paymentEvent("evt_" + UUID.randomUUID(), id, totalOf(id));
        long t = now();
        String hex = hmacHex(SECRET, t, body);
        // uppercase hex, spaces after the comma
        postWebhook(body, "t=" + t + ", v1=" + hex.toUpperCase()).then().statusCode(200);
        assertThat((String) get(customer, id).path("payment_status")).isEqualTo("PAID");

        // text/plain content type (some clients post the raw string)
        String id2 = placeOk(customer, restaurant);
        String body2 = paymentEvent("evt_" + UUID.randomUUID(), id2, totalOf(id2));
        io.restassured.RestAssured.given()
                .contentType("text/plain")
                .header("X-Signature", signature(SECRET, now(), body2))
                .body(body2)
                .post("/api/payments/webhook")
                .then()
                .statusCode(200);
    }

    @Test
    void paymentAmountMismatchDoesNotAllowAcceptance() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);
        String body = paymentEvent("evt_" + UUID.randomUUID(), id, 1);
        postWebhook(body, signature(SECRET, now(), body)).then().statusCode(anyOf(400, 422));
        status(restaurant, id, "ACCEPTED").then().statusCode(409);
        assertThat(statusOf(id)).isEqualTo("PLACED");
    }

    // ---- helpers ----

    static org.hamcrest.Matcher<Integer> anyOf(Integer... codes) {
        return org.hamcrest.Matchers.in(codes);
    }
}
