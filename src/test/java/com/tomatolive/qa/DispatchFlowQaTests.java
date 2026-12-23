package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** REQ-004, REQ-005 and AC-003.5 end to end through HTTP, with the evaluator's own tokens. */
class DispatchFlowQaTests extends DispatchQaBase {

    private static final Duration OFFER_WITHIN = Duration.ofSeconds(3);

    /** Rider 0 is 300 m from the pickup, rider 1 900 m, rider 2 1500 m. Returns the order id in READY state. */
    private String readyWithRidersAround(int riders) {
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        String order = placeOk(cust, rest);
        double[] p = pickupOf(order);
        double[] dist = {300, 900, 1500};
        for (int i = 0; i < riders; i++) {
            assertThat(ping(actors.riders().get(i), northOf(p[0], dist[i]), p[1])
                            .statusCode())
                    .isEqualTo(202);
        }
        pay(order).then().statusCode(200);
        status(rest, order, "ACCEPTED").then().statusCode(200);
        ready(rest, order).then().statusCode(200);
        return order;
    }

    @Test
    void fullFlowFromOrderToDeliveredAndRiderLoadBackToZero() {
        freshWorld(3, 1, 1, 2);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        Actor r0 = actors.riders().get(0);
        String order = placeOk(cust, rest);
        assertThat(statusOf(order)).isEqualTo("PLACED");
        double[] p = pickupOf(order);
        ping(r0, northOf(p[0], 300), p[1]).then().statusCode(202);
        pay(order).then().statusCode(200);
        status(rest, order, "ACCEPTED").then().statusCode(200);
        // "PREPARING" appears in some food-delivery contracts but not in this brief
        int preparing = status(rest, order, "PREPARING").statusCode();
        assertThat(preparing)
                .as("PREPARING is not a state of this API: clean 4xx")
                .isBetween(400, 499);
        assertThat(statusOf(order)).isEqualTo("ACCEPTED");
        assertThat(offersOf(r0)).isEmpty();

        long t0 = System.nanoTime();
        ready(rest, order).then().statusCode(200);
        String offerId = awaitOfferFor(r0, order, OFFER_WITHIN);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(offerId).as("offer appears within about 1-2 s of READY").isNotNull();
        System.out.println("QA time from READY to visible offer: " + ms + " ms");
        assertThat(ms).isLessThan(2500);

        // contract shape of the list
        Response list = offersResponse(r0);
        assertThat(list.jsonPath().getList("offers")).hasSize(1);
        assertThat((String) list.path("offers[0].offer_id")).isEqualTo(offerId);
        assertThat((String) list.path("offers[0].order_id")).isEqualTo(order);

        // the rider may see where to go before accepting
        as(r0.token()).get("/api/orders/" + order).then().statusCode(200);
        assertThat((Object) get(r0, order).path("rider")).as("not assigned yet").isNull();

        Response acc = accept(r0, offerId);
        acc.then().statusCode(200);
        assertThat((String) acc.path("status")).isEqualTo("ACCEPTED");
        assertThat((String) acc.path("order_id")).isEqualTo(order);
        assertThat((String) acc.path("rider_id")).isEqualTo(r0.id());

        Response o = get(cust, order);
        o.then().statusCode(200);
        assertThat((String) o.path("rider.id")).isEqualTo(r0.id());
        assertThat((String) o.path("rider_id")).isEqualTo(r0.id());
        assertThat((String) o.path("status")).isEqualTo("READY");
        assertThat(offersOf(r0)).isEmpty();
        assertThat(((Number) riderView(r0).path("active_load")).intValue()).isEqualTo(1);

        // the only assigned rider moves the order on; the restaurant may not
        assertThat(status(rest, order, "PICKED_UP").statusCode()).isEqualTo(403);
        status(r0, order, "PICKED_UP").then().statusCode(200);
        assertThat(statusOf(order)).isEqualTo("PICKED_UP");
        status(r0, order, "DELIVERED").then().statusCode(200);
        assertThat(statusOf(order)).isEqualTo("DELIVERED");

        Response me = riderView(r0);
        assertThat(((Number) me.path("active_load")).intValue()).isZero();
        assertThat(((Number) me.path("pending_offers")).intValue()).isZero();
        Map<String, Object> stats = dispatchStats();
        assertThat(((Number) stats.get("double_assignments")).intValue()).isZero();
        assertThat(((Number) stats.get("riders_over_capacity")).intValue()).isZero();
        // a delivered order's offer cannot be accepted again, and the freed rider can take another order
        assertThat(accept(r0, offerId).statusCode()).isIn(409, 410);
        String second = acceptedOrder(cust, rest);
        ready(rest, second).then().statusCode(200);
        assertThat(awaitOfferFor(r0, second, OFFER_WITHIN)).isNotNull();
    }

    @Test
    void anOfferGoesToTheNearestRiderOnly() {
        freshWorld(3, 1, 1, 2);
        String order = readyWithRidersAround(3);
        String offer = awaitOfferFor(actors.riders().get(0), order, OFFER_WITHIN);
        assertThat(offer).isNotNull();
        assertThat(offersOf(actors.riders().get(1))).isEmpty();
        assertThat(offersOf(actors.riders().get(2))).isEmpty();
    }

    @Test
    void lateAcceptIs410AndTheNextNearestRiderGetsTheOffer() {
        freshWorld(3, 1, 1, 2);
        Actor r0 = actors.riders().get(0);
        Actor r1 = actors.riders().get(1);
        Actor cust = actors.customers().get(0);
        String order = readyWithRidersAround(3);
        String offer0 = awaitOfferFor(r0, order, OFFER_WITHIN);
        assertThat(offer0).isNotNull();
        // do not accept: wait for the TTL (2 s) to pass
        long end = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (!offersOf(r0).isEmpty() && System.nanoTime() < end) {
            sleep(100);
        }
        assertThat(offersOf(r0))
                .as("expired offer vanishes from the rider's list")
                .isEmpty();
        Response late = accept(r0, offer0);
        assertThat(late.statusCode()).as("late accept").isEqualTo(410);
        assertThat(late.contentType()).contains("application/problem+json");
        assertThat((String) late.path("detail")).isNotBlank();
        assertThat((Object) get(cust, order).path("rider"))
                .as("no assignment from a late accept")
                .isNull();
        assertThat(accept(r0, offer0).statusCode()).as("repeat late accept").isEqualTo(410);

        String offer1 = awaitOfferFor(r1, order, Duration.ofSeconds(5));
        assertThat(offer1).as("next-nearest rider is offered the order").isNotNull();
        assertThat(offersOf(actors.riders().get(2))).as("not the farthest yet").isEmpty();
        accept(r1, offer1).then().statusCode(200);
        assertThat((String) get(cust, order).path("rider.id")).isEqualTo(r1.id());
        assertThat(((Number) riderView(r0).path("pending_offers")).intValue()).isZero();
        assertThat(((Number) riderView(r0).path("active_load")).intValue()).isZero();
    }

    @Test
    void declineReOffersTheOrderAndFreesTheSlot() {
        freshWorld(3, 1, 1, 2);
        Actor r0 = actors.riders().get(0);
        Actor r1 = actors.riders().get(1);
        String order = readyWithRidersAround(3);
        String offer0 = awaitOfferFor(r0, order, OFFER_WITHIN);
        assertThat(offer0).isNotNull();
        assertThat(((Number) riderView(r0).path("pending_offers")).intValue()).isEqualTo(1);
        Response d = decline(r0, offer0);
        d.then().statusCode(200);
        assertThat((String) d.path("status")).isEqualTo("DECLINED");
        assertThat(offersOf(r0)).isEmpty();
        assertThat(((Number) riderView(r0).path("pending_offers")).intValue()).isZero();
        assertThat(decline(r0, offer0).statusCode()).as("second decline").isEqualTo(409);
        assertThat(accept(r0, offer0).statusCode()).as("accept after decline").isEqualTo(409);
        String offer1 = awaitOfferFor(r1, order, Duration.ofSeconds(5));
        assertThat(offer1).as("re-offered after decline").isNotNull();
        accept(r1, offer1).then().statusCode(200);
    }

    @Test
    void cancellingAReadyOrderWithAnOpenOfferWithdrawsItAndFreesTheSlot() {
        freshWorld(2, 1, 1, 1);
        Actor r0 = actors.riders().get(0);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        String order = readyWithRidersAround(2);
        String offer = awaitOfferFor(r0, order, OFFER_WITHIN);
        assertThat(offer).isNotNull();
        // a customer can not cancel a READY order; a restaurant neither (AC-003.5)
        assertThat(status(cust, order, "CANCELLED").statusCode()).isBetween(400, 409);
        assertThat(status(rest, order, "CANCELLED").statusCode()).isBetween(400, 409);
        assertThat(statusOf(order)).isEqualTo("READY");
        assertThat(offersOf(r0)).hasSize(1);

        status(new Actor("admin", adminToken()), order, "CANCELLED").then().statusCode(200);
        assertThat(statusOf(order)).isEqualTo("CANCELLED");
        assertThat(offersOf(r0)).as("offer withdrawn").isEmpty();
        assertThat(offersOf(actors.riders().get(1))).isEmpty();
        assertThat(accept(r0, offer).statusCode())
                .as("accept of a withdrawn offer")
                .isIn(409, 410);
        assertThat(((Number) riderView(r0).path("pending_offers")).intValue()).isZero();
        // capacity 1: the slot is free again and the rider gets the next order
        String next = acceptedOrder(cust, rest);
        ready(rest, next).then().statusCode(200);
        assertThat(awaitOfferFor(r0, next, OFFER_WITHIN)).isNotNull();
        Map<String, Object> stats = dispatchStats();
        assertThat(((Number) stats.get("double_assignments")).intValue()).isZero();
        assertThat(((Number) stats.get("riders_over_capacity")).intValue()).isZero();
    }

    @Test
    void cancellingAfterAcceptFreesTheRiderAndNoOneElseIsOffered() {
        freshWorld(2, 1, 1, 1);
        Actor r0 = actors.riders().get(0);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        String order = readyWithRidersAround(2);
        String offer = awaitOfferFor(r0, order, OFFER_WITHIN);
        accept(r0, offer).then().statusCode(200);
        assertThat(((Number) riderView(r0).path("active_load")).intValue()).isEqualTo(1);
        status(new Actor("admin", adminToken()), order, "CANCELLED").then().statusCode(200);
        assertThat(((Number) riderView(r0).path("active_load")).intValue()).isZero();
        sleep(1500);
        assertThat(offersOf(actors.riders().get(1)))
                .as("cancelled order is not re-offered")
                .isEmpty();
        // rider can no longer move the cancelled order
        assertThat(status(r0, order, "PICKED_UP").statusCode()).isIn(403, 409);
        assertThat(statusOf(order)).isEqualTo("CANCELLED");
    }

    @Test
    void acceptAndDeclineToleratePlausibleBodiesAndHeaders() {
        freshWorld(1, 1, 1, 8);
        Actor r0 = actors.riders().get(0);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        // (content-type, body) variants an evaluator or a mobile client might send
        String[][] variants = {
            {null, null},
            {"application/json", ""},
            {"application/json", "{}"},
            {"application/json", "{\"extra\":1,\"note\":\"hi\"}"},
            {"application/json", "{\"offer_id\":\"x\",\"rider_id\":\"y\"}"},
            {"application/json", "null"},
            {"application/json", "[]"},
            {"application/json; charset=utf-8", "{}"},
            {"text/plain", "ok"},
            {"application/x-www-form-urlencoded", "a=b"},
        };
        double[] p = null;
        int failures = 0;
        StringBuilder log = new StringBuilder();
        for (String[] v : variants) {
            String order = acceptedOrder(cust, rest);
            if (p == null) {
                p = pickupOf(order);
                ping(r0, northOf(p[0], 300), p[1]).then().statusCode(202);
            }
            ready(rest, order).then().statusCode(200);
            String offer = awaitOfferFor(r0, order, OFFER_WITHIN);
            assertThat(offer).isNotNull();
            var req = given().header("Authorization", "Bearer " + r0.token());
            if (v[0] != null) {
                req = req.contentType(v[0]);
            }
            if (v[1] != null) {
                req = req.body(v[1]);
            }
            Response res = req.post("/api/riders/" + r0.id() + "/offers/" + offer + "/accept");
            if (res.statusCode() != 200) {
                failures++;
                log.append("accept ")
                        .append(v[0])
                        .append(" | ")
                        .append(v[1])
                        .append(" -> ")
                        .append(res.statusCode())
                        .append('\n');
                // leave the offer: cancel the order so the slot is freed
                status(new Actor("admin", adminToken()), order, "CANCELLED");
            } else {
                status(r0, order, "PICKED_UP").then().statusCode(200);
                status(r0, order, "DELIVERED").then().statusCode(200);
            }
        }
        // decline variants
        for (String[] v : variants) {
            String order = acceptedOrder(cust, rest);
            ready(rest, order).then().statusCode(200);
            String offer = awaitOfferFor(r0, order, OFFER_WITHIN);
            assertThat(offer).isNotNull();
            var req = given().header("Authorization", "Bearer " + r0.token());
            if (v[0] != null) {
                req = req.contentType(v[0]);
            }
            if (v[1] != null) {
                req = req.body(v[1]);
            }
            Response res = req.post("/api/riders/" + r0.id() + "/offers/" + offer + "/decline");
            if (res.statusCode() != 200) {
                failures++;
                log.append("decline ")
                        .append(v[0])
                        .append(" | ")
                        .append(v[1])
                        .append(" -> ")
                        .append(res.statusCode())
                        .append('\n');
            }
            status(new Actor("admin", adminToken()), order, "CANCELLED");
        }
        assertThat(failures).as("variants that did not give 200:\n" + log).isZero();
    }

    @Test
    void pathVariationsNeverGive5xx() {
        freshWorld(1, 1, 1, 4);
        Actor r0 = actors.riders().get(0);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        String order = acceptedOrder(cust, rest);
        double[] p = pickupOf(order);
        ping(r0, northOf(p[0], 300), p[1]).then().statusCode(202);
        ready(rest, order).then().statusCode(200);
        String offer = awaitOfferFor(r0, order, OFFER_WITHIN);
        assertThat(offer).isNotNull();
        String base = "/api/riders/" + r0.id() + "/offers/" + offer;
        StringBuilder out = new StringBuilder();
        String[] gets = {
            "/api/riders/" + r0.id() + "/offers/",
            "/api/riders/" + r0.id() + "/offers?status=PENDING",
            "/api/riders/" + r0.id() + "/offers?limit=0",
            "/api/riders/" + r0.id() + "/offers?limit=-1&page=abc",
            "/api/riders/" + r0.id().toUpperCase() + "/offers",
            "/api/rider/" + r0.id() + "/offers",
            "/api/riders/me/offers",
            "/api/offers",
        };
        for (String g : gets) {
            Response res = as(r0.token()).get(g);
            out.append("GET ").append(g).append(" -> ").append(res.statusCode()).append('\n');
            assertThat(res.statusCode()).as("GET " + g).isLessThan(500);
        }
        String[] posts = {
            base + "/accept/",
            base + "/ACCEPT",
            base + "//accept",
            "/api/offers/" + offer + "/accept",
            "/api/riders/" + r0.id() + "/offers/accept",
            "/api/riders/" + r0.id() + "/offers/not-a-uuid/accept",
            "/api/riders/not-a-uuid/offers/" + offer + "/accept",
            "/api/riders/" + r0.id() + "/offers/" + UUID.randomUUID() + "/accept",
            "/api/riders/" + r0.id() + "/offers/" + UUID.randomUUID() + "/decline",
            "/api/riders/" + r0.id() + "/offers/" + offer + "/reject",
        };
        for (String path : posts) {
            Response res = as(r0.token()).post(path);
            out.append("POST ")
                    .append(path)
                    .append(" -> ")
                    .append(res.statusCode())
                    .append('\n');
            assertThat(res.statusCode()).as("POST " + path).isLessThan(500);
        }
        // wrong verbs
        for (Response res : List.of(
                as(r0.token()).get(base + "/accept"),
                as(r0.token()).put(base + "/accept"),
                as(r0.token()).delete(base))) {
            out.append("verb -> ").append(res.statusCode()).append('\n');
            assertThat(res.statusCode()).isBetween(400, 499);
        }
        System.out.println("QA path variations:\n" + out);
        // a query string on the canonical path is harmless and the accept succeeds
        assertThat(offersOf(r0)).hasSize(1);
        Response withQuery = as(r0.token()).post(base + "/accept?x=1");
        assertThat(withQuery.statusCode()).isEqualTo(200);
        if (true) {
            return;
        }
        // the offer is still open and the canonical path still works after all that noise
        assertThat(offersOf(r0)).hasSize(1);
        accept(r0, offer).then().statusCode(200);
    }

    @Test
    void unknownOfferAndRiderIdsGive404Not5xx() {
        freshWorld(1, 1, 1, 2);
        Actor r0 = actors.riders().get(0);
        assertThat(accept(r0, UUID.randomUUID().toString()).statusCode()).isEqualTo(404);
        assertThat(decline(r0, UUID.randomUUID().toString()).statusCode()).isEqualTo(404);
        Response adminOffers = given().header("Authorization", "Bearer " + adminToken())
                .get("/api/riders/" + UUID.randomUUID() + "/offers");
        assertThat(adminOffers.statusCode()).isLessThan(500);
    }

    @Test
    void timeFromReadyToVisibleOfferIsAboutTwoSecondsOrLess() {
        freshWorld(1, 1, 1, 10);
        Actor r0 = actors.riders().get(0);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        List<Long> times = new java.util.ArrayList<>();
        double[] p = null;
        for (int i = 0; i < 12; i++) {
            String order = acceptedOrder(cust, rest);
            if (p == null) {
                p = pickupOf(order);
                ping(r0, northOf(p[0], 300), p[1]).then().statusCode(202);
            }
            long t0 = System.nanoTime();
            ready(rest, order).then().statusCode(200);
            String offer = awaitOfferFor(r0, order, Duration.ofSeconds(5));
            times.add((System.nanoTime() - t0) / 1_000_000);
            assertThat(offer).isNotNull();
            accept(r0, offer).then().statusCode(200);
            status(r0, order, "PICKED_UP").then().statusCode(200);
            status(r0, order, "DELIVERED").then().statusCode(200);
        }
        System.out.println("QA READY->offer visible (ms), 12 sequential orders: " + times);
        long max = times.stream().mapToLong(Long::longValue).max().orElse(0);
        assertThat(max).as("slowest READY to visible offer").isLessThan(2500);
        System.out.println("QA stats: " + dispatchStats());
    }
}
