package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** One error format (AC-001.4), docs (AC-001.5) and rate limiting not hurting evaluator traffic (REQ-012). */
class ErrorFormatDocsAndRateLimitQaTests extends QaSupport {

    private void assertProblem(Response r, int expectedStatus) {
        assertThat(r.statusCode()).as(r.asString()).isEqualTo(expectedStatus);
        assertThat(r.contentType()).startsWith("application/problem+json");
        Map<String, Object> body = r.jsonPath().getMap("$");
        assertThat(body).containsKeys("type", "title", "status", "detail", "instance");
        assertThat(((Number) body.get("status")).intValue()).isEqualTo(expectedStatus);
        assertThat(r.asString())
                .doesNotContain("Exception")
                .doesNotContain("\tat ")
                .doesNotContain("org.springframework");
    }

    @Test
    void everyErrorStatusUsesTheProblemFormat() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);

        // 400 validation (with errors[]), 400 malformed JSON, 400 bad uuid, 400 missing key
        Response v = as(customer.token())
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .body(Map.of("restaurant_id", restaurant.id(), "items", List.of()))
                .post("/api/orders");
        assertProblem(v, 400);
        assertThat(v.jsonPath().getList("errors")).isNotEmpty();
        assertProblem(
                as(customer.token())
                        .header("Idempotency-Key", "k-" + UUID.randomUUID())
                        .body("{bad json")
                        .post("/api/orders"),
                400);
        assertProblem(as(customer.token()).get("/api/orders/not-a-uuid"), 400);
        assertProblem(as(customer.token()).body(Map.of("a", 1)).post("/api/orders"), 400);
        // negative quantity and bad latitude
        assertProblem(
                as(customer.token())
                        .header("Idempotency-Key", "k-" + UUID.randomUUID())
                        .body(Map.of(
                                "restaurant_id",
                                restaurant.id(),
                                "items",
                                List.of(Map.of("item_id", "x", "quantity", -1))))
                        .post("/api/orders"),
                400);
        assertProblem(
                as(actors.riders().get(0).token())
                        .body(Map.of("lat", 123.0, "lng", 77.0))
                        .post("/api/riders/" + actors.riders().get(0).id() + "/location"),
                400);

        // 401: none, garbage, expired-looking
        assertProblem(given().get("/api/orders/" + id), 401);
        assertProblem(as("not.a.jwt").get("/api/orders/" + id), 401);
        assertProblem(given().header("Authorization", "Basic abc").get("/api/orders/" + id), 401);

        // 403 wrong role
        assertProblem(status(customer, id, "ACCEPTED"), 403);
        assertProblem(as(actors.restaurants().get(0).token()).body(Map.of()).post("/api/orders"), 403);

        // 404 unknown order, unknown route
        assertProblem(as(customer.token()).get("/api/orders/" + UUID.randomUUID()), 404);
        assertProblem(as(customer.token()).get("/api/nope"), 404);

        // 405
        assertProblem(as(customer.token()).delete("/api/orders/" + id), 405);

        // 409 illegal / unpaid
        assertProblem(status(restaurant, id, "READY"), 409);

        // 415 wrong content type
        assertProblem(
                given().header("Authorization", "Bearer " + customer.token())
                        .header("Idempotency-Key", "k-" + UUID.randomUUID())
                        .contentType("application/xml")
                        .body("<a/>")
                        .post("/api/orders"),
                415);

        // 422 idempotency conflict
        String key = "k-" + UUID.randomUUID();
        place(customer, restaurant, key).then().statusCode(201);
        assertProblem(
                as(customer.token())
                        .header("Idempotency-Key", key)
                        .body(Map.of(
                                "restaurant_id",
                                restaurant.id(),
                                "items",
                                List.of(Map.of("name", "different", "quantity", 9, "price", 1))))
                        .post("/api/orders"),
                422);

        // webhook errors share the format
        String body = paymentEvent("evt_" + UUID.randomUUID(), id, totalOf(id));
        assertProblem(postWebhook(body, signature("bad", now(), body)), 401);
        assertProblem(postWebhook(body, null), 400);
        assertProblem(postWebhook("{}", signature(SECRET, now(), "{}")), 400);
        assertProblem(
                postWebhook(
                        paymentEvent(
                                "evt_" + UUID.randomUUID(), UUID.randomUUID().toString(), 5),
                        signature(
                                SECRET,
                                now(),
                                paymentEvent(
                                        "evt_" + UUID.randomUUID(),
                                        UUID.randomUUID().toString(),
                                        5))),
                401);
        String dup = paymentEvent("evt_" + UUID.randomUUID(), id, totalOf(id));
        postWebhook(dup, signature(SECRET, now(), dup)).then().statusCode(200);
        assertProblem(postWebhook(dup, signature(SECRET, now(), dup)), 409);
    }

    @Test
    void error429UsesTheProblemFormatAndRetryAfter() {
        // login is limited per IP (burst 60 per the defaults); hammer it from this IP.
        Response last = null;
        for (int i = 0; i < 90; i++) {
            last = given().contentType(ContentType.JSON)
                    .body(Map.of("email", "nobody@example.com", "password", "wrong"))
                    .post("/api/auth/login");
            if (last.statusCode() == 429) {
                break;
            }
        }
        assertThat(last).isNotNull();
        assertProblem(last, 429);
        assertThat(last.header("Retry-After")).isNotNull();
    }

    @Test
    void docsServeHtmlAndOpenApiListsTheContractEndpoints() {
        Response html = given().header("Accept", "text/html").get("/docs");
        assertThat(html.statusCode()).isEqualTo(200);
        assertThat(html.contentType()).contains("text/html");
        assertThat(html.asString()).contains("swagger-ui");
        // curl-style and no-Accept requests
        assertThat(given().get("/docs").statusCode()).isEqualTo(200);
        assertThat(given().header("Accept", "*/*").get("/docs").statusCode()).isEqualTo(200);
        // Swagger UI assets that the page references must resolve (otherwise /docs is a blank page)
        assertThat(given().get("/swagger-ui/swagger-ui-bundle.js").statusCode()).isEqualTo(200);
        assertThat(given().get("/swagger-ui/swagger-ui.css").statusCode()).isEqualTo(200);

        Response json = given().header("Accept", "application/json").get("/docs");
        assertThat(json.statusCode()).isEqualTo(200);
        Map<String, Object> paths = json.jsonPath().getMap("paths");
        assertThat(paths.keySet())
                .contains(
                        "/api/orders",
                        "/api/orders/{id}",
                        "/api/orders/{id}/status",
                        "/api/payments/webhook",
                        "/api/eval/actors",
                        "/api/riders/{id}/location",
                        "/api/auth/login");
        assertThat(given().get("/v3/api-docs").statusCode()).isEqualTo(200);
        assertThat(given().get("/docs/openapi.json").statusCode()).isEqualTo(200);
        // health is public and UP
        given().get("/actuator/health").then().statusCode(200);
    }

    @Test
    void openApiAlsoListsRiderOfferAndTrackContractWhenBuilt() {
        // Contract endpoints of later milestones: reported, not required for M1-M2.
        Map<String, Object> paths = given().header("Accept", "application/json")
                .get("/docs")
                .jsonPath()
                .getMap("paths");
        List<String> missing = new ArrayList<>();
        for (String p : List.of(
                "/api/riders/{id}/offers", "/api/riders/{id}/offers/{offerId}/accept", "/api/orders/{id}/track")) {
            if (!paths.containsKey(p)) {
                missing.add(p);
            }
        }
        System.out.println("QA-INFO openapi missing later-milestone endpoints: " + missing);
    }

    @Test
    void rateLimitingDoesNotThrottleEvaluatorLikeTrafficFromOneIp() throws Exception {
        // 40 customers/100 riders style load, all from this one IP, many tokens.
        Actors big = evalActors(100, 3, 40, 2);
        Actor restaurant = big.restaurants().get(0);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<Integer>> codes = new ArrayList<>();
            // 100 riders ping 3 times each (inside the per-rider burst)
            for (Actor rider : big.riders()) {
                for (int i = 0; i < 3; i++) {
                    codes.add(pool.submit(() -> as(rider.token())
                            .body(Map.of("lat", 12.97, "lng", 77.59))
                            .post("/api/riders/" + rider.id() + "/location")
                            .statusCode()));
                }
            }
            // 40 customers place 5 orders each, then read them
            List<String> ids = new ArrayList<>();
            for (Actor c : big.customers()) {
                for (int i = 0; i < 5; i++) {
                    codes.add(pool.submit((Callable<Integer>) () -> {
                        Response r = place(c, restaurant, "qa-" + UUID.randomUUID());
                        if (r.statusCode() == 201) {
                            synchronized (ids) {
                                ids.add(c.token() + "|" + r.path("id"));
                            }
                        }
                        return r.statusCode();
                    }));
                }
            }
            List<Integer> all = new ArrayList<>();
            for (Future<Integer> f : codes) {
                all.add(f.get(60, TimeUnit.SECONDS));
            }
            assertThat(all).doesNotContain(429);
            assertThat(all.stream().filter(c -> c == 201).count()).isEqualTo(200);

            // webhooks for 150 orders from one IP in a burst
            List<Future<Integer>> hooks = new ArrayList<>();
            for (String entry : ids.subList(0, 150)) {
                String[] parts = entry.split("\\|");
                hooks.add(pool.submit(() -> {
                    String orderId = parts[1];
                    double total =
                            ((Number) as(parts[0]).get("/api/orders/" + orderId).path("total")).doubleValue();
                    String body = paymentEvent("evt_" + UUID.randomUUID(), orderId, total);
                    return postWebhook(body, signature(SECRET, now(), body)).statusCode();
                }));
            }
            for (Future<Integer> f : hooks) {
                assertThat(f.get(60, TimeUnit.SECONDS)).isEqualTo(200);
            }
            // 300 GETs by customers (default bucket is per token: 50/s, burst 200)
            List<Future<Integer>> reads = new ArrayList<>();
            for (String entry : ids) {
                String[] parts = entry.split("\\|");
                reads.add(pool.submit(
                        () -> as(parts[0]).get("/api/orders/" + parts[1]).statusCode()));
            }
            for (Future<Integer> f : reads) {
                assertThat(f.get(60, TimeUnit.SECONDS)).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
