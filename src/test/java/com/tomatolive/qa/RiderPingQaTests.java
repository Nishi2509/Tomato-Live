package com.tomatolive.qa;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** REQ-004 as the evaluator sees it: POST /api/riders/:id/location and presence. */
class RiderPingQaTests extends DispatchQaBase {

    @Test
    void validPingIs202WithTheDocumentedBody() {
        freshWorld(2, 1, 1, 2);
        Actor r = actors.riders().get(0);
        Response res = ping(r, 12.9716, 77.5946);
        res.then().statusCode(202);
        assertThat(res.path("rider_id").toString()).isEqualTo(r.id());
        assertThat((Boolean) res.path("online")).isTrue();
        assertThat(res.path("ts").toString()).isNotBlank();
        // optional fields heading, speed, ts
        as(r.token())
                .body(Map.of(
                        "lat",
                        12.97,
                        "lng",
                        77.59,
                        "heading",
                        90,
                        "speed",
                        12.5,
                        "ts",
                        java.time.Instant.now().toString()))
                .post("/api/riders/" + r.id() + "/location")
                .then()
                .statusCode(202);
        // the rider can read its own position back
        Response me = riderView(r);
        me.then().statusCode(200);
        assertThat((Boolean) me.path("online")).isTrue();
        assertThat(((Number) me.path("lat")).doubleValue()).isEqualTo(12.97, org.assertj.core.data.Offset.offset(1e-4));
    }

    @Test
    void boundaryCoordinatesAreAccepted() {
        freshWorld(1, 1, 1, 2);
        Actor r = actors.riders().get(0);
        List<String> bad = new ArrayList<>();
        for (double[] p : new double[][] {
            {0, 0},
            {-33.86, 151.2},
            {85, 10},
            {-85, 10},
            {85.06, 10},
            {-86, 10},
            {89.9, 10},
            {90, 180},
            {-90, -180},
            {10, 180},
            {10, -180}
        }) {
            sleep(520); // the ping limit is 2 per second per rider (REQ-012), burst 30
            int code = ping(r, p[0], p[1]).statusCode();
            if (code != 202) {
                bad.add(p[0] + "," + p[1] + " -> " + code);
            }
        }
        assertThat(bad)
                .as("valid lat/lng (within +-90 / +-180) must give 202, never 5xx")
                .isEmpty();
    }

    @Test
    void invalidAndOutOfRangeBodiesAre400WithFieldErrorsAndNever5xx() {
        freshWorld(1, 1, 1, 2);
        Actor r = actors.riders().get(0);
        List<Map<String, Object>> bad = new ArrayList<>();
        bad.add(Map.of("lat", 90.0001, "lng", 10));
        bad.add(Map.of("lat", -90.0001, "lng", 10));
        bad.add(Map.of("lat", 10, "lng", 180.0001));
        bad.add(Map.of("lat", 10, "lng", -180.5));
        bad.add(Map.of("lat", 1e9, "lng", 1e9));
        bad.add(Map.of("lat", 10));
        bad.add(Map.of("lng", 10));
        bad.add(Map.of());
        bad.add(Map.of("lat", "abc", "lng", 10));
        bad.add(Map.of("lat", 10, "lng", 10, "heading", 361));
        bad.add(Map.of("lat", 10, "lng", 10, "heading", -1));
        bad.add(Map.of("lat", 10, "lng", 10, "speed", -5));
        Map<String, Object> nulls = new HashMap<>();
        nulls.put("lat", null);
        nulls.put("lng", null);
        bad.add(nulls);
        for (Map<String, Object> body : bad) {
            sleep(520);
            Response res = as(r.token()).body(body).post("/api/riders/" + r.id() + "/location");
            assertThat(res.statusCode()).as("body %s", body).isEqualTo(400);
            assertThat(res.contentType()).contains("application/problem+json");
            assertThat(res.asString()).doesNotContain("Exception").doesNotContain("\tat ");
        }
        // raw bodies
        for (String raw :
                new String[] {"", "not json", "[]", "null", "{\"lat\":", "{\"lat\":1e999,\"lng\":1}", "\"x\""}) {
            sleep(520);
            Response res = as(r.token()).body(raw).post("/api/riders/" + r.id() + "/location");
            assertThat(res.statusCode()).as("raw '%s'", raw).isBetween(400, 499);
        }
        // the rider is still fine afterwards
        ping(r, 12.9, 77.5).then().statusCode(202);
    }

    @Test
    void tolerantBodiesDoNotBreak() {
        freshWorld(1, 1, 1, 2);
        Actor r = actors.riders().get(0);
        // extra fields are ignored; numeric strings, epoch ts: accepted or a clean 400, never 5xx
        int extra = as(r.token())
                .body(Map.of("lat", 12.9, "lng", 77.5, "accuracy", 5, "battery", 80, "foo", "bar"))
                .post("/api/riders/" + r.id() + "/location")
                .statusCode();
        assertThat(extra).as("extra fields").isEqualTo(202);
        for (Object ts : new Object[] {
            System.currentTimeMillis() / 1000,
            System.currentTimeMillis(),
            "garbage",
            0,
            -1,
            "2999-01-01T00:00:00Z",
            "2001-01-01T00:00:00Z"
        }) {
            sleep(520);
            int code = as(r.token())
                    .body(Map.of("lat", 12.9, "lng", 77.5, "ts", ts))
                    .post("/api/riders/" + r.id() + "/location")
                    .statusCode();
            assertThat(code).as("ts=%s", ts).isIn(202, 204, 400);
        }
        int strings = as(r.token())
                .body("{\"lat\":\"12.9\",\"lng\":\"77.5\"}")
                .post("/api/riders/" + r.id() + "/location")
                .statusCode();
        assertThat(strings).isBetween(200, 499);
        // plain text content type with a JSON body
        int plain = given().header("Authorization", "Bearer " + r.token())
                .contentType("text/plain")
                .body("{\"lat\":12.9,\"lng\":77.5}")
                .post("/api/riders/" + r.id() + "/location")
                .statusCode();
        assertThat(plain).isBetween(200, 499);
    }

    @Test
    void wrongRiderAndWrongRolesAreRefused() {
        freshWorld(2, 1, 1, 2);
        Actor r0 = actors.riders().get(0);
        Actor r1 = actors.riders().get(1);
        assertThat(ping(r1, 12.9, 77.5).statusCode()).isEqualTo(202);
        // r1 pings with r0's id
        Response res =
                as(r1.token()).body(Map.of("lat", 12.9, "lng", 77.5)).post("/api/riders/" + r0.id() + "/location");
        assertThat(res.statusCode()).isEqualTo(403);
        assertThat(res.contentType()).contains("application/problem+json");
        // customer, restaurant, admin
        for (String token : new String[] {
            actors.customers().get(0).token(), actors.restaurants().get(0).token(), adminToken()
        }) {
            assertThat(as(token)
                            .body(Map.of("lat", 12.9, "lng", 77.5))
                            .post("/api/riders/" + r0.id() + "/location")
                            .statusCode())
                    .isEqualTo(403);
        }
        // no token / bad token
        assertThat(given().contentType(ContentType.JSON)
                        .body(Map.of("lat", 1, "lng", 1))
                        .post("/api/riders/" + r0.id() + "/location")
                        .statusCode())
                .isEqualTo(401);
        assertThat(as("garbage")
                        .body(Map.of("lat", 1, "lng", 1))
                        .post("/api/riders/" + r0.id() + "/location")
                        .statusCode())
                .isEqualTo(401);
        // unknown id and non-uuid id
        assertThat(as(r0.token())
                        .body(Map.of("lat", 1, "lng", 1))
                        .post("/api/riders/" + UUID.randomUUID() + "/location")
                        .statusCode())
                .isEqualTo(403);
        assertThat(as(r0.token())
                        .body(Map.of("lat", 1, "lng", 1))
                        .post("/api/riders/not-a-uuid/location")
                        .statusCode())
                .isBetween(400, 404);
        // r0's position was never changed by those refused calls
        assertThat(riderView(r0).path("lat") == null || ((Number) riderView(r0).path("lat")).doubleValue() != 1.0)
                .isTrue();
    }

    @Test
    void aSilentRiderGoesOfflineAfter60SecondsAndIsSkippedByDispatch() {
        freshWorld(2, 1, 1, 2);
        Actor near = actors.riders().get(0);
        Actor far = actors.riders().get(1);
        Actor cust = actors.customers().get(0);
        Actor rest = actors.restaurants().get(0);
        String order = placeOk(cust, rest);
        double[] p = pickupOf(order);
        assertThat(ping(near, northOf(p[0], 200), p[1]).statusCode()).isEqualTo(202);
        assertThat(ping(far, northOf(p[0], 1500), p[1]).statusCode()).isEqualTo(202);
        assertThat((Boolean) riderView(near).path("online")).isTrue();
        // near stays silent; far keeps pinging every 8 s for 62 s
        long end = System.nanoTime() + 62_000_000_000L;
        while (System.nanoTime() < end) {
            sleep(8_000);
            assertThat(ping(far, northOf(p[0], 1500), p[1]).statusCode()).isEqualTo(202);
        }
        sleep(1_000);
        assertThat((Boolean) riderView(near).path("online"))
                .as("silent rider offline")
                .isFalse();
        assertThat((Boolean) riderView(far).path("online")).isTrue();
        // dispatch skips the offline rider although it is nearer
        pay(order).then().statusCode(200);
        status(rest, order, "ACCEPTED").then().statusCode(200);
        ready(rest, order).then().statusCode(200);
        assertThat(awaitOfferFor(far, order, java.time.Duration.ofSeconds(4)))
                .as("offer to the online rider")
                .isNotNull();
        assertThat(offersOf(near)).as("offline rider gets nothing").isEmpty();
        // a ping brings it back online
        assertThat(ping(near, northOf(p[0], 200), p[1]).statusCode()).isEqualTo(202);
        assertThat((Boolean) riderView(near).path("online")).isTrue();
    }

    /**
     * Evidence for a risk, not a bug: riders made by the eval hook are online only for 60 s unless the
     * evaluator pings them (the brief says riders silent for 60 s go offline, so this is by design).
     */
    @Test
    void evalRidersThatNeverPingAreOfflineAfterAMinute() {
        freshWorld(2, 1, 1, 2);
        Actor r = actors.riders().get(0);
        assertThat((Boolean) riderView(r).path("online"))
                .as("online right after the eval hook")
                .isTrue();
        sleep(63_000);
        boolean online = (Boolean) riderView(r).path("online");
        System.out.println("QA eval rider online after 63 s without a ping: " + online);
        assertThat(online).isFalse();
    }
}
