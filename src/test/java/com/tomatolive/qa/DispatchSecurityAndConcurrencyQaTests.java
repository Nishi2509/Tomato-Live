package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Authorisation of the rider endpoints, concurrent accepts, and the surge admin endpoint. */
class DispatchSecurityAndConcurrencyQaTests extends DispatchQaBase {

    private String readyOrderNear(Actor rider, double metres) {
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        String order = placeOk(cust, rest);
        double[] p = pickupOf(order);
        ping(rider, northOf(p[0], metres), p[1]).then().statusCode(202);
        pay(order).then().statusCode(200);
        status(rest, order, "ACCEPTED").then().statusCode(200);
        ready(rest, order).then().statusCode(200);
        return order;
    }

    @Test
    void otherRidersCustomersAndRestaurantsCannotUseSomeoneElsesOffer() {
        freshWorld(2, 1, 1, 2);
        Actor r0 = actors.riders().get(0);
        Actor r1 = actors.riders().get(1);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        String order = readyOrderNear(r0, 300);
        String offer = awaitOfferFor(r0, order, Duration.ofSeconds(3));
        assertThat(offer).isNotNull();
        // ping r1 far away so it is online but never the nearest
        double[] p = pickupOf(order);
        ping(r1, northOf(p[0], 1800), p[1]).then().statusCode(202);

        String r0Offers = "/api/riders/" + r0.id() + "/offers";
        String r0Offer = r0Offers + "/" + offer;
        // another rider: list under the other id
        assertThat(as(r1.token()).get(r0Offers).statusCode()).isEqualTo(403);
        // another rider: accept / decline under their own id with the foreign offer id
        assertThat(accept(r1, offer).statusCode()).isEqualTo(404);
        assertThat(decline(r1, offer).statusCode()).isEqualTo(404);
        // another rider: accept / decline under the owner's id
        assertThat(as(r1.token()).post(r0Offer + "/accept").statusCode()).isEqualTo(403);
        assertThat(as(r1.token()).post(r0Offer + "/decline").statusCode()).isEqualTo(403);
        // the other rider sees nothing of it
        assertThat(offersOf(r1)).isEmpty();
        // customer, restaurant, no token, garbage token
        for (Actor a : List.of(cust, rest)) {
            assertThat(as(a.token()).get(r0Offers).statusCode())
                    .as("list as " + a.id())
                    .isEqualTo(403);
            assertThat(as(a.token()).post(r0Offer + "/accept").statusCode()).isEqualTo(403);
            assertThat(as(a.token()).post(r0Offer + "/decline").statusCode()).isEqualTo(403);
        }
        assertThat(given().get(r0Offers).statusCode()).isEqualTo(401);
        assertThat(given().post(r0Offer + "/accept").statusCode()).isEqualTo(401);
        assertThat(as("x.y.z").post(r0Offer + "/accept").statusCode()).isEqualTo(401);
        // admin may list but not accept on the rider's behalf (decided in T-012)
        String admin = adminToken();
        assertThat(as(admin).get(r0Offers).statusCode()).isEqualTo(200);
        assertThat(as(admin).post(r0Offer + "/accept").statusCode()).isEqualTo(403);
        assertThat(as(admin).post(r0Offer + "/decline").statusCode()).isEqualTo(403);
        // nothing changed: the owner's offer is still open and still acceptable; order not assigned by the attacks
        assertThat((Object) get(cust, order).path("rider")).isNull();
        assertThat(offersOf(r0)).hasSize(1);
        accept(r0, offer).then().statusCode(200);
        // a rider who is not assigned may not move the order; the customer can read it
        assertThat(status(r1, order, "PICKED_UP").statusCode()).isEqualTo(403);
        assertThat(status(cust, order, "DELIVERED").statusCode()).isIn(403, 409);
        assertThat(statusOf(order)).isEqualTo("READY");
    }

    @Test
    void riderEndpointsRefuseNonRidersForPingAndGet() {
        freshWorld(1, 1, 1, 2);
        Actor r0 = actors.riders().get(0);
        Actor cust = actors.customers().get(0);
        assertThat(as(cust.token()).get("/api/riders/" + r0.id()).statusCode()).isEqualTo(403);
        assertThat(as(actors.restaurants().get(0).token())
                        .get("/api/riders/" + r0.id())
                        .statusCode())
                .isEqualTo(403);
        assertThat(given().get("/api/riders/" + r0.id()).statusCode()).isEqualTo(401);
        assertThat(as(adminToken()).get("/api/riders/" + r0.id()).statusCode()).isEqualTo(200);
    }

    @Test
    void twentyFiveParallelAcceptsOfOneOfferGiveExactlyOneWinner() throws Exception {
        freshWorld(2, 1, 1, 2);
        Actor r0 = actors.riders().get(0);
        Actor r1 = actors.riders().get(1);
        Actor cust = actors.customers().get(0);
        String order = readyOrderNear(r0, 300);
        String offer = awaitOfferFor(r0, order, Duration.ofSeconds(3));
        assertThat(offer).isNotNull();
        double[] p = pickupOf(order);
        ping(r1, northOf(p[0], 1800), p[1]).then().statusCode(202);

        int n = 25;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            final boolean intruder = i % 5 == 4; // 5 accepts from the other rider, using both paths
            final int k = i;
            fs.add(pool.submit((Callable<Integer>) () -> {
                go.await();
                if (intruder) {
                    return k % 2 == 0
                            ? as(r1.token())
                                    .post("/api/riders/" + r1.id() + "/offers/" + offer + "/accept")
                                    .statusCode()
                            : as(r1.token())
                                    .post("/api/riders/" + r0.id() + "/offers/" + offer + "/accept")
                                    .statusCode();
                }
                return accept(r0, offer).statusCode();
            }));
        }
        go.countDown();
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : fs) {
            codes.add(f.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();
        long ok = codes.stream().filter(c -> c == 200).count();
        assertThat(ok).as("exactly one 200 in " + codes).isEqualTo(1);
        assertThat(codes)
                .as("only 200, 403, 404 and 409 are legitimate")
                .allMatch(c -> List.of(200, 403, 404, 409).contains(c));
        assertThat((String) get(cust, order).path("rider.id")).isEqualTo(r0.id());
        assertThat(((Number) riderView(r0).path("active_load")).intValue()).isEqualTo(1);
        assertThat(((Number) riderView(r0).path("pending_offers")).intValue()).isZero();
        assertThat(((Number) riderView(r1).path("active_load")).intValue()).isZero();
        Map<String, Object> stats = dispatchStats();
        assertThat(((Number) stats.get("double_assignments")).intValue()).isZero();
        assertThat(((Number) stats.get("riders_over_capacity")).intValue()).isZero();
    }

    @Test
    void parallelAcceptAndCancelEndConsistently() throws Exception {
        for (int round = 0; round < 6; round++) {
            freshWorld(1, 1, 1, 1);
            Actor r0 = actors.riders().get(0);
            Actor cust = actors.customers().get(0);
            String order = readyOrderNear(r0, 300);
            String offer = awaitOfferFor(r0, order, Duration.ofSeconds(3));
            assertThat(offer).isNotNull();
            String admin = adminToken();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<Integer> a = pool.submit(() -> {
                go.await();
                return accept(r0, offer).statusCode();
            });
            Future<Integer> c = pool.submit(() -> {
                go.await();
                return as(admin)
                        .body(Map.of("status", "CANCELLED"))
                        .post("/api/orders/" + order + "/status")
                        .statusCode();
            });
            go.countDown();
            int acceptCode = a.get(20, TimeUnit.SECONDS);
            int cancelCode = c.get(20, TimeUnit.SECONDS);
            pool.shutdown();
            assertThat(cancelCode).as("round %d cancel", round).isEqualTo(200);
            assertThat(acceptCode).as("round %d accept", round).isIn(200, 409, 410);
            assertThat(statusOf(order)).isEqualTo("CANCELLED");
            assertThat(((Number) riderView(r0).path("active_load")).intValue())
                    .as("round %d load", round)
                    .isZero();
            assertThat(((Number) riderView(r0).path("pending_offers")).intValue())
                    .as("round %d pending", round)
                    .isZero();
            assertThat(offersOf(r0)).isEmpty();
        }
    }

    @Test
    void surgeEndpointShapeAndAdminOnly() {
        freshWorld(1, 1, 1, 1);
        Actor r0 = actors.riders().get(0);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        Response empty = as(adminToken()).get("/api/admin/surge");
        empty.then().statusCode(200);
        assertThat(empty.jsonPath().getMap("$").keySet()).containsExactly("cells");
        for (String t : new String[] {r0.token(), cust.token(), rest.token()}) {
            assertThat(as(t).get("/api/admin/surge").statusCode()).isEqualTo(403);
            assertThat(as(t).get("/api/admin/dispatch/stats").statusCode()).isEqualTo(403);
        }
        assertThat(given().get("/api/admin/surge").statusCode()).isEqualTo(401);
        assertThat(given().get("/api/admin/dispatch/stats").statusCode()).isEqualTo(401);

        // demand: 6 READY orders for 1 rider of capacity 1 in one area -> a cell with BUSY or SURGE
        double[] p = null;
        for (int i = 0; i < 6; i++) {
            String o = placeOk(cust, rest);
            if (p == null) {
                p = pickupOf(o);
                ping(r0, northOf(p[0], 300), p[1]).then().statusCode(202);
            }
            pay(o).then().statusCode(200);
            status(rest, o, "ACCEPTED").then().statusCode(200);
            ready(rest, o).then().statusCode(200);
        }
        Response surge = null;
        String level = "NORMAL";
        long end = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < end) {
            surge = as(adminToken()).get("/api/admin/surge");
            surge.then().statusCode(200);
            List<Map<String, Object>> cells = surge.jsonPath().getList("cells");
            if (!cells.isEmpty()) {
                Map<String, Object> cell = cells.get(0);
                assertThat(cell.keySet()).containsExactlyInAnyOrder("cell", "level", "ratio", "demand", "supply");
                level = String.valueOf(cell.get("level"));
                assertThat(level).isIn("NORMAL", "BUSY", "SURGE");
                if (!level.equals("NORMAL")) {
                    break;
                }
            }
            sleep(500);
        }
        System.out.println("QA surge cells: " + surge.asString());
        assertThat(level).as("6 READY orders for 1 slot is BUSY or SURGE").isIn("BUSY", "SURGE");
        // the 30 s offer timeout contract is untouched; the offer rows are within their own TTL
        assertThat(offersOf(r0)).hasSizeLessThanOrEqualTo(1);
        // nothing double assigned while surging
        assertThat(((Number) dispatchStats().get("double_assignments")).intValue())
                .isZero();
    }

    @Test
    void noUnexpectedStatusFromExploratoryOfferProbes() {
        freshWorld(2, 1, 1, 2);
        Actor r0 = actors.riders().get(0);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        AtomicInteger bad = new AtomicInteger();
        List<String> seen = new ArrayList<>();
        String order = readyOrderNear(r0, 300);
        String offer = awaitOfferFor(r0, order, Duration.ofSeconds(3));
        String huge = "{\"x\":\"" + "A".repeat(1_500_000) + "\"}";
        List<Response> rs = new ArrayList<>();
        rs.add(as(r0.token()).body(huge).post("/api/riders/" + r0.id() + "/offers/" + offer + "/decline"));
        rs.add(given().header("Authorization", "Bearer " + r0.token())
                .contentType("application/xml")
                .body("<a/>")
                .post("/api/riders/" + r0.id() + "/offers/" + offer + "/accept"));
        rs.add(given().header("Authorization", "Bearer")
                .post("/api/riders/" + r0.id() + "/offers/" + offer + "/accept"));
        rs.add(given().header("Authorization", "Basic abc")
                .post("/api/riders/" + r0.id() + "/offers/" + offer + "/accept"));
        rs.add(as(r0.token()).get("/api/riders/" + r0.id() + "/offers?x=" + "y".repeat(9000)));
        rs.add(as(r0.token()).body("{\"lat\":12.9,\"lng\":77.5}").post("/api/riders/" + r0.id() + "/offers"));
        // order status by rider on an order not assigned to it
        rs.add(status(r0, order, "DELIVERED"));
        rs.add(status(r0, order, "PICKED_UP"));
        rs.add(status(r0, UUID.randomUUID().toString(), "PICKED_UP"));
        rs.add(as(r0.token()).get("/api/orders/" + UUID.randomUUID()));
        for (Response r : rs) {
            seen.add(String.valueOf(r.statusCode()));
            if (r.statusCode() >= 500) {
                bad.incrementAndGet();
            }
        }
        System.out.println("QA exploratory offer probe codes: " + seen);
        assertThat(bad.get()).as("5xx among " + seen).isZero();
        // the huge decline either was refused or declined; either way no inconsistent state
        Map<String, Object> stats = dispatchStats();
        assertThat(((Number) stats.get("double_assignments")).intValue()).isZero();
        assertThat(((Number) stats.get("riders_over_capacity")).intValue()).isZero();
        assertThat(cust.id()).isNotBlank();
        assertThat(rest.id()).isNotBlank();
    }
}
