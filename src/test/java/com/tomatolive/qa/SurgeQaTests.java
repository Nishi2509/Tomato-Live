package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

/**
 * REQ-014 surge-aware assignment over HTTP. The surge calculator runs every second here (the test profile pins it
 * off elsewhere) and the offer TTL is 2 s (context {@link DispatchQaBase}). Levels are read from
 * GET /api/admin/surge, the effect on dispatch from the rider's offer list.
 */
class SurgeQaTests extends DispatchQaBase {

    private Response surge() {
        return given().header("Authorization", "Bearer " + adminToken()).get("/api/admin/surge");
    }

    /** The cell entries as maps. */
    private List<Map<String, Object>> cells() {
        Response r = surge();
        r.then().statusCode(200);
        assertThat(r.jsonPath().getMap("$").keySet()).containsExactly("cells");
        return r.jsonPath().getList("cells");
    }

    private String highestLevel() {
        String top = "NORMAL";
        for (Map<String, Object> c : cells()) {
            String level = String.valueOf(c.get("level"));
            if ("SURGE".equals(level)) {
                return level;
            }
            if ("BUSY".equals(level)) {
                top = level;
            }
        }
        return top;
    }

    private void awaitLevel(String level, Duration max) {
        Awaitility.await()
                .atMost(max)
                .pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> assertThat(highestLevel()).isEqualTo(level));
    }

    @Test
    void levelsRiseWithDemandAndFallBackWhenDemandOrSupplyChanges() {
        freshWorld(3, 1, 1, 1);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        // find the pickup point from a first order, then put the three riders next to it
        String first = acceptedOrder(customer, restaurant);
        double[] p = pickupOf(first);
        for (int i = 0; i < 3; i++) {
            ping(actors.riders().get(i), northOf(p[0], 100 + 40 * i), p[1])
                    .then()
                    .statusCode(202);
        }
        // plenty of supply, little demand: not a surge (no cell, or a NORMAL one)
        sleep(2500);
        assertThat(highestLevel()).isEqualTo("NORMAL");

        // demand far above supply: 12 READY orders for 3 single-slot riders
        List<String> orders = new ArrayList<>();
        orders.add(first);
        for (int i = 0; i < 11; i++) {
            orders.add(acceptedOrder(customer, restaurant));
        }
        for (String id : orders) {
            ready(restaurant, id).then().statusCode(200);
        }
        awaitLevel("SURGE", Duration.ofSeconds(12));
        Map<String, Object> hot = cells().stream()
                .filter(c -> "SURGE".equals(c.get("level")))
                .findFirst()
                .orElseThrow();
        assertThat(hot).containsKeys("cell", "level", "ratio", "demand", "supply");
        assertThat(((Number) hot.get("ratio")).doubleValue()).isGreaterThanOrEqualTo(2.0);
        assertThat(((Number) hot.get("demand")).doubleValue()).isGreaterThanOrEqualTo(6.0);
        assertThat(((String) hot.get("cell"))).hasSize(5);
        System.out.println("QA surge: hot cell " + hot);

        // demand disappears: the level falls back, but not instantly (hysteresis), and ends NORMAL or gone
        for (String id : orders) {
            as(adminToken())
                    .body(Map.of("status", "CANCELLED"))
                    .post("/api/orders/" + id + "/status")
                    .then()
                    .statusCode(200);
        }
        awaitLevel("NORMAL", Duration.ofSeconds(25));
        System.out.println("QA surge: cells after cancelling everything " + cells());
        assertThat(((Number) dispatchStats().get("double_assignments")).intValue())
                .isZero();
    }

    @Test
    void whenRidersWorkOffTheDemandTheLevelFallsBack() {
        freshWorld(10, 1, 1, 1);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String first = acceptedOrder(customer, restaurant);
        double[] p = pickupOf(first);
        // 2 riders near, 8 stuck far away
        for (int i = 0; i < 2; i++) {
            ping(actors.riders().get(i), northOf(p[0], 100 + 30 * i), p[1])
                    .then()
                    .statusCode(202);
        }
        for (int i = 2; i < 10; i++) {
            ping(actors.riders().get(i), northOf(p[0], 50_000 + 1000 * i), p[1])
                    .then()
                    .statusCode(202);
        }
        List<String> orders = new ArrayList<>(List.of(first));
        for (int i = 0; i < 7; i++) {
            orders.add(acceptedOrder(customer, restaurant));
        }
        for (String id : orders) {
            ready(restaurant, id).then().statusCode(200);
        }
        awaitLevel("SURGE", Duration.ofSeconds(12));
        // more supply arrives (the far riders come to the restaurant) and every rider takes and delivers what it is
        // offered: demand is worked off and the level must fall back
        long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        int delivered = 0;
        String level = "SURGE";
        while (System.nanoTime() < end && (delivered < orders.size() || !"NORMAL".equals(level))) {
            for (int i = 0; i < 10; i++) {
                Actor r = actors.riders().get(i);
                ping(r, northOf(p[0], 150 + 20 * i), p[1]);
                for (Map<String, Object> o : offersOf(r)) {
                    if (accept(r, String.valueOf(o.get("offer_id"))).statusCode() == 200) {
                        String order = String.valueOf(o.get("order_id"));
                        status(r, order, "PICKED_UP").then().statusCode(200);
                        status(r, order, "DELIVERED").then().statusCode(200);
                        delivered++;
                    }
                }
            }
            level = highestLevel();
            sleep(800);
        }
        System.out.println("QA surge: delivered " + delivered + " of " + orders.size() + ", final level " + level
                + " cells " + cells());
        assertThat(delivered).isEqualTo(orders.size());
        assertThat(level).as("no demand left").isEqualTo("NORMAL");
        assertThat(((Number) dispatchStats().get("double_assignments")).intValue())
                .isZero();
        assertThat(((Number) dispatchStats().get("riders_over_capacity")).intValue())
                .isZero();
    }

    @Test
    void surgeWidensTheRadiusSoAFarRiderGetsAnOfferOnlyWhileDemandIsHigh() {
        freshWorld(1, 1, 1, 1);
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        Actor rider = actors.riders().get(0);
        String first = acceptedOrder(customer, restaurant);
        double[] p = pickupOf(first);
        double farLat = northOf(p[0], 8500); // 8.5 km: beyond the default 6 km and the BUSY 8 km, inside SURGE's 10 km
        ping(rider, farLat, p[1]).then().statusCode(202);

        ready(restaurant, first).then().statusCode(200);
        // one order and no supply in its cell: ratio 1 (BUSY), radius at most 8 km: still no offer
        long until = System.nanoTime() + Duration.ofSeconds(7).toNanos();
        while (System.nanoTime() < until) {
            ping(rider, farLat, p[1]);
            assertThat(offersOf(rider))
                    .as("rider 8.5 km away is out of reach at low demand")
                    .isEmpty();
            sleep(1000);
        }
        String level1 = highestLevel();
        System.out.println("QA surge: level with one waiting order and no rider in the cell: " + level1);
        assertThat(level1).isIn("NORMAL", "BUSY");

        // more waiting orders: SURGE, radius up to 10 km, the far rider is now reachable
        List<String> more = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String id = acceptedOrder(customer, restaurant);
            ready(restaurant, id).then().statusCode(200);
            more.add(id);
        }
        awaitLevel("SURGE", Duration.ofSeconds(12));
        String found = null;
        long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < end && found == null) {
            ping(rider, farLat, p[1]);
            List<Map<String, Object>> offers = offersOf(rider);
            if (!offers.isEmpty()) {
                found = String.valueOf(offers.get(0).get("offer_id"));
            }
            sleep(500);
        }
        assertThat(found)
                .as("the far rider is offered an order once the radius widened")
                .isNotNull();
        String level = jdbc.sql("SELECT surge_level FROM offer WHERE id = :id")
                .param("id", UUID.fromString(found))
                .query(String.class)
                .single();
        assertThat(level).as("the offer records the surge level").isEqualTo("SURGE");
        // a late order whose latest offer was made at SURGE is explained by high demand
        String offeredOrder = jdbc.sql("SELECT order_id FROM offer WHERE id = :id")
                .param("id", UUID.fromString(found))
                .query(UUID.class)
                .single()
                .toString();
        jdbc.sql("UPDATE orders SET promised_at = now() - interval '3 minutes' WHERE id = :id")
                .param("id", UUID.fromString(offeredOrder))
                .update();
        sweepDelays();
        Response delays =
                given().header("Authorization", "Bearer " + adminToken()).get("/api/admin/delays?limit=500");
        List<Map<String, Object>> items = delays.jsonPath().getList("items");
        Map<String, Object> mine = items.stream()
                .filter(m -> offeredOrder.equals(String.valueOf(m.get("order_id"))))
                .findFirst()
                .orElse(null);
        System.out.println("QA surge: delay classification of the surge-offered late order: " + mine);
        assertThat(mine).as("the late order is listed").isNotNull();
        assertThat(String.valueOf(mine.get("primary_reason")) + "/" + mine.get("secondary_reason"))
                .as("high demand explains it, as primary or secondary reason")
                .contains("HIGH_DEMAND");
        // the 30 s contract timeout is unchanged at SURGE: expires_at - created_at (here the QA context uses 2 s)
        Number ttl = jdbc.sql("SELECT extract(epoch FROM expires_at - created_at) FROM offer WHERE id = :id")
                .param("id", UUID.fromString(found))
                .query(Number.class)
                .single();
        assertThat(ttl.doubleValue())
                .as("surge does not shorten the configured offer timeout")
                .isBetween(1.9, 2.1);
        // accepting works as usual
        accept(rider, found).then().statusCode(200);
        assertThat(((Number) dispatchStats().get("double_assignments")).intValue())
                .isZero();
        assertThat(((Number) dispatchStats().get("riders_over_capacity")).intValue())
                .isZero();
    }

    @Test
    void surgeEndpointIsAdminOnlyAndMachineReadable() {
        freshWorld(1, 1, 1, 1);
        for (Actor a : List.of(
                actors.customers().get(0),
                actors.restaurants().get(0),
                actors.riders().get(0))) {
            as(a.token()).get("/api/admin/surge").then().statusCode(403);
        }
        given().get("/api/admin/surge").then().statusCode(401);
        given().header("Authorization", "Bearer junk")
                .get("/api/admin/surge")
                .then()
                .statusCode(401);
        Response ok = surge();
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(ok.contentType()).contains("application/json");
        assertThat(ok.jsonPath().getList("cells")).isNotNull();
    }
}
