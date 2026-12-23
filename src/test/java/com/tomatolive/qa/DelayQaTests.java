package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * REQ-008 AC-008.3 black-box: staged late orders are classified into the fixed taxonomy and exposed to admin on
 * GET /api/admin/delays. State is driven through the HTTP API; only the clock is staged, by backdating the
 * order's own timestamps (there is no other way to make an order ten minutes old inside a test). The
 * 60 s sweeper is switched on here (the test profile turns it off) so one test can watch the real scheduled job;
 * the others trigger a sweep through the service to stay fast. Offers expire after 2 s.
 */
@TestPropertySource(
        properties = {
            "app.dispatch.workers=4",
            "app.dispatch.offer-timeout-seconds=2",
            "app.support.delay-sweep-enabled=true"
        })
class DelayQaTests extends QaSupport {

    private void sweep() {
        sweepDelays();
    }

    private Response delays(String query) {
        return given().header("Authorization", "Bearer " + adminToken())
                .get("/api/admin/delays" + (query == null ? "" : "?" + query));
    }

    /** The item for the order, or null when it is not listed. */
    private Map<String, Object> itemOf(String orderId) {
        Response r = delays("limit=500");
        r.then().statusCode(200);
        List<Map<String, Object>> items = r.jsonPath().getList("items");
        return items.stream()
                .filter(i -> orderId.equals(String.valueOf(i.get("order_id"))))
                .findFirst()
                .orElse(null);
    }

    private void backdate(String orderId, String column, int minutesAgo) {
        jdbc.sql("UPDATE orders SET " + column + " = now() - make_interval(mins => :m) WHERE id = :id")
                .param("m", minutesAgo)
                .param("id", UUID.fromString(orderId))
                .update();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> evidence(Map<String, Object> item) {
        return (Map<String, Object>) item.get("evidence");
    }

    private String reasonOf(String orderId) {
        sweep();
        Map<String, Object> item = itemOf(orderId);
        return item == null ? null : String.valueOf(item.get("primary_reason"));
    }

    @Test
    void unpaidPlacedOrderIsPaymentPendingOnlyOnceItIsLate() {
        freshWorld(1, 1, 1, 2);
        String id = placeOk(actors.customers().get(0), actors.restaurants().get(0));
        assertThat(reasonOf(id)).as("a fresh order is on time and not listed").isNull();

        backdate(id, "placed_at", 15);
        assertThat(reasonOf(id)).isEqualTo("PAYMENT_PENDING");
        Map<String, Object> item = itemOf(id);
        assertThat(item.get("secondary_reason")).isNull();
        Map<String, Object> ev = evidence(item);
        assertThat(ev).containsKeys("order_id", "status", "late", "placed_at", "age_seconds", "payment_status");
        assertThat(ev.get("status")).isEqualTo("PLACED");
        assertThat(ev.get("payment_status")).isEqualTo("UNPAID");
        assertThat(((Number) ev.get("age_seconds")).longValue()).isGreaterThanOrEqualTo(15 * 60);
        assertThat(item).containsKeys("first_detected_at", "classified_at");
    }

    @Test
    void paidButNotAcceptedIsRestaurantAcceptDelay() {
        freshWorld(1, 1, 1, 2);
        String id = placeOk(actors.customers().get(0), actors.restaurants().get(0));
        pay(id).then().statusCode(200);
        backdate(id, "placed_at", 15);
        backdate(id, "paid_at", 8);
        assertThat(reasonOf(id)).isEqualTo("RESTAURANT_ACCEPT_DELAY");
        assertThat(evidence(itemOf(id))).containsKeys("paid_at", "unaccepted_seconds");
    }

    @Test
    void acceptedButNotReadyPastPrepTimeIsRestaurantPrep() {
        freshWorld(1, 1, 1, 2);
        String id =
                acceptedOrder(actors.customers().get(0), actors.restaurants().get(0));
        assertThat(reasonOf(id)).as("just accepted: on time").isNull();
        backdate(id, "accepted_at", 40);
        backdate(id, "promised_at", 5);
        assertThat(reasonOf(id)).isEqualTo("RESTAURANT_PREP");
        Map<String, Object> ev = evidence(itemOf(id));
        assertThat(ev).containsKeys("accepted_at", "prep_minutes", "prep_deadline", "overrun_seconds");
    }

    @Test
    void readyWithNoRiderNearbyIsNoRiderAvailableAndAHealthyOrderIsNot() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        String id = acceptedOrder(customer, restaurant);
        double[] p = pickupOf(id);
        // the only rider is about 60 km away: outside every search radius
        ping(rider, northOf(p[0], 60_000), p[1]).then().statusCode(202);
        ready(restaurant, id).then().statusCode(200);
        sleep(2500);
        assertThat(offersOf(rider)).isEmpty();
        assertThat(reasonOf(id)).as("READY for seconds only: not late").isNull();

        backdate(id, "ready_at", 4);
        backdate(id, "promised_at", 3);
        assertThat(reasonOf(id)).isEqualTo("NO_RIDER_AVAILABLE");
        Map<String, Object> ev = evidence(itemOf(id));
        assertThat(ev).containsKeys("ready_at", "waiting_seconds", "total_offers");
        assertThat(((Number) ev.get("waiting_seconds")).longValue()).isGreaterThanOrEqualTo(240);
        assertThat(((Number) ev.get("total_offers")).intValue()).isZero();
    }

    @Test
    void repeatedUnansweredOffersAreOfferTimeouts() {
        freshWorld(3, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = acceptedOrder(customer, restaurant);
        double[] p = pickupOf(id);
        for (int i = 0; i < 3; i++) {
            ping(actors.riders().get(i), northOf(p[0], 100 + 50 * i), p[1])
                    .then()
                    .statusCode(202);
        }
        ready(restaurant, id).then().statusCode(200);
        // nobody answers: each offer expires after 2 s and the order moves to the next rider
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(25))
                .pollInterval(Duration.ofMillis(500))
                .until(() -> jdbc.sql("SELECT count(*) FROM offer WHERE order_id = :o AND status = 'EXPIRED'")
                                .param("o", UUID.fromString(id))
                                .query(Long.class)
                                .single()
                        >= 2);
        backdate(id, "promised_at", 3);
        assertThat(reasonOf(id)).isEqualTo("OFFER_TIMEOUTS");
        Map<String, Object> ev = evidence(itemOf(id));
        assertThat(((Number) ev.get("expired_offers")).intValue()).isGreaterThanOrEqualTo(2);
        assertThat(ev).containsKeys("total_offers", "expired_offers_limit");
    }

    @Test
    void rowsClearWhenTheOrderIsOnTimeAgainOrFinishedAndTheEndpointIsAdminOnly() {
        freshWorld(1, 1, 3, 2);
        Actor c0 = actors.customers().get(0);
        Actor c1 = actors.customers().get(1);
        Actor c2 = actors.customers().get(2);
        Actor restaurant = actors.restaurants().get(0);

        // three late orders: unpaid (to cancel), unpaid (to accept), accepted-and-overdue (to push the promise out)
        String toCancel = placeOk(c0, restaurant);
        String toAccept = placeOk(c1, restaurant);
        String toPush = acceptedOrder(c2, restaurant);
        backdate(toCancel, "placed_at", 15);
        backdate(toAccept, "placed_at", 15);
        backdate(toPush, "accepted_at", 40);
        backdate(toPush, "promised_at", 5);
        sweep();
        assertThat(itemOf(toCancel)).isNotNull();
        assertThat(itemOf(toAccept)).isNotNull();
        assertThat(itemOf(toPush)).isNotNull();
        String firstSeen = String.valueOf(itemOf(toPush).get("first_detected_at"));
        sweep();
        assertThat(String.valueOf(itemOf(toPush).get("first_detected_at")))
                .as("one row per order: first detection is kept on later sweeps")
                .isEqualTo(firstSeen);
        long rows = jdbc.sql("SELECT count(*) FROM delay_classification WHERE order_id = :o")
                .param("o", UUID.fromString(toPush))
                .query(Long.class)
                .single();
        assertThat(rows).isEqualTo(1);

        // counts: every reason key is present, the three are counted
        Response all = delays(null);
        all.then().statusCode(200);
        Map<String, Object> counts = all.jsonPath().getMap("counts");
        assertThat(counts)
                .containsKeys(
                        "NOT_LATE",
                        "PAYMENT_PENDING",
                        "RESTAURANT_ACCEPT_DELAY",
                        "RESTAURANT_PREP",
                        "OFFER_TIMEOUTS",
                        "NO_RIDER_AVAILABLE",
                        "HIGH_DEMAND",
                        "RIDER_DELAYED",
                        "UNKNOWN");
        assertThat(((Number) counts.get("PAYMENT_PENDING")).intValue()).isEqualTo(2);
        assertThat(((Number) counts.get("RESTAURANT_PREP")).intValue()).isEqualTo(1);

        // filters
        Response onlyPrep = delays("reason=RESTAURANT_PREP");
        onlyPrep.then().statusCode(200);
        assertThat(onlyPrep.jsonPath().getList("items.order_id")).containsExactly(toPush);
        assertThat(delays("limit=1").jsonPath().getList("items")).hasSize(1);
        delays("limit=0").then().statusCode(400);
        delays("limit=501").then().statusCode(400);
        delays("reason=NOPE").then().statusCode(400);
        delays("since=garbage").then().statusCode(400);
        assertThat(delays("since=2999-01-01T00:00:00Z").jsonPath().getList("items"))
                .isEmpty();
        assertThat(delays("since=2000-01-01T00:00:00Z").jsonPath().getList("items"))
                .hasSize(3);

        // (1) cancelled: gone
        as(adminToken())
                .body(Map.of("status", "CANCELLED"))
                .post("/api/orders/" + toCancel + "/status")
                .then()
                .statusCode(200);
        // (2) paid and accepted: PLACED over 10 min is no longer the yardstick, promised_at is in the future
        String body = paymentEvent(
                "evt_" + UUID.randomUUID(),
                toAccept,
                ((Number) get(c1, toAccept).path("total")).doubleValue());
        postWebhook(body, signature(SECRET, now(), body)).then().statusCode(200);
        status(restaurant, toAccept, "ACCEPTED").then().statusCode(200);
        // (3) the promise moves out: on time again
        jdbc.sql("UPDATE orders SET promised_at = now() + interval '30 minutes', accepted_at = now() WHERE id = :id")
                .param("id", UUID.fromString(toPush))
                .update();
        sweep();
        assertThat(itemOf(toCancel)).as("cancelled order leaves the list").isNull();
        assertThat(itemOf(toAccept)).as("accepted order is on time again").isNull();
        assertThat(itemOf(toPush)).as("promise pushed out: on time again").isNull();
        assertThat(delays(null).jsonPath().getMap("counts").values().stream()
                        .mapToInt(v -> ((Number) v).intValue())
                        .sum())
                .isZero();

        // a delivered order is never listed either
        backdate(toPush, "promised_at", 5);
        backdate(toPush, "accepted_at", 40);
        sweep();
        assertThat(itemOf(toPush)).isNotNull();
        as(adminToken())
                .body(Map.of("status", "CANCELLED"))
                .post("/api/orders/" + toPush + "/status")
                .then()
                .statusCode(200);
        sweep();
        assertThat(itemOf(toPush)).as("terminal order is removed").isNull();

        // authorisation
        for (Actor a : List.of(c0, restaurant, actors.riders().get(0))) {
            as(a.token()).get("/api/admin/delays").then().statusCode(403);
        }
        given().get("/api/admin/delays").then().statusCode(401);
        given().header("Authorization", "Bearer junk")
                .get("/api/admin/delays")
                .then()
                .statusCode(401);
    }

    @Test
    void theScheduledSweepFindsAnOfflineRiderAsRiderDelayed() {
        freshWorld(1, 1, 1, 2);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        String id = acceptedOrder(customer, restaurant);
        double[] p = pickupOf(id);
        ping(rider, northOf(p[0], 100), p[1]).then().statusCode(202);
        ready(restaurant, id).then().statusCode(200);
        String offer = awaitOfferFor(rider, id, Duration.ofSeconds(10));
        assertThat(offer).isNotNull();
        accept(rider, offer).then().statusCode(200);
        backdate(id, "promised_at", 3);
        // the rider goes silent: offline after 60 s, then the 60 s job must name it. Nobody calls sweep() here.
        long end = System.nanoTime() + Duration.ofSeconds(190).toNanos();
        String reason = null;
        String trigger = null;
        while (System.nanoTime() < end) {
            Map<String, Object> item = itemOf(id);
            if (item != null && "RIDER_DELAYED".equals(item.get("primary_reason"))) {
                reason = "RIDER_DELAYED";
                trigger = String.valueOf(evidence(item).get("trigger"));
                break;
            }
            sleep(2000);
        }
        assertThat(reason).as("the scheduled sweep classifies the silent rider").isEqualTo("RIDER_DELAYED");
        assertThat(trigger).isEqualTo("RIDER_OFFLINE");
        // and when the rider is back and moving, the order stops being RIDER_DELAYED after the next sweep (<= 60 s)
        for (int i = 0; i < 4; i++) {
            ping(rider, northOf(p[0], 90 - i * 10), p[1]).then().statusCode(202);
            sleep(600);
        }
        status(rider, id, "PICKED_UP").then().statusCode(200);
        status(rider, id, "DELIVERED").then().statusCode(200);
        long end2 = System.nanoTime() + Duration.ofSeconds(130).toNanos();
        Map<String, Object> item = itemOf(id);
        while (item != null && System.nanoTime() < end2) {
            sleep(3000);
            item = itemOf(id);
        }
        assertThat(item)
                .as("delivered order is dropped from the list by the scheduled sweep")
                .isNull();
    }
}
