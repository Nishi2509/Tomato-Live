package com.tomatolive.rider.internal;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.tomatolive.rider.NearbyRider;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.rider.RiderMoved;
import com.tomatolive.rider.RiderWentOffline;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;

@Import(RiderLocationTests.Events.class)
class RiderLocationTests extends RiderIntegrationBase {

    @TestComponent
    static class Events {
        final List<RiderMoved> moved = new ArrayList<>();
        final List<RiderWentOffline> offline = new ArrayList<>();

        @EventListener
        synchronized void on(RiderMoved e) {
            moved.add(e);
        }

        @EventListener
        synchronized void on(RiderWentOffline e) {
            offline.add(e);
        }
    }

    @Autowired
    RiderLocator locator;

    @Autowired
    Events events;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    OfflineSweeper sweeper;

    @Autowired
    LocationSampler sampler;

    @BeforeEach
    void clearEvents() {
        events.moved.clear();
        events.offline.clear();
    }

    private RequestSpecification as(String token) {
        return given().auth().oauth2(token).contentType(ContentType.JSON);
    }

    private void ping(UUID rider, double lat, double lng) {
        as(token(rider))
                .body(Map.of("lat", lat, "lng", lng))
                .post("/api/riders/{id}/location", rider)
                .then()
                .statusCode(202);
    }

    @Test
    void ownPingIsAcceptedAndOtherRiderIsForbidden() {
        List<UUID> r = newRiders(2, 2);
        as(token(r.get(0)))
                .body(Map.of("lat", 12.97, "lng", 77.59, "heading", 90, "speed", 5.5))
                .post("/api/riders/{id}/location", r.get(0))
                .then()
                .statusCode(202)
                .body("rider_id", equalTo(r.get(0).toString()))
                .body("online", equalTo(true))
                .body("ts", notNullValue());
        as(token(r.get(0)))
                .body(Map.of("lat", 12.97, "lng", 77.59))
                .post("/api/riders/{id}/location", r.get(1))
                .then()
                .statusCode(403)
                .body("code", equalTo("forbidden"));
        as(tokens().issue(r.get(0), Role.CUSTOMER))
                .body(Map.of("lat", 12.97, "lng", 77.59))
                .post("/api/riders/{id}/location", r.get(0))
                .then()
                .statusCode(403);
        given().contentType(ContentType.JSON)
                .body(Map.of("lat", 1, "lng", 1))
                .post("/api/riders/{id}/location", r.get(0))
                .then()
                .statusCode(401);
    }

    @Test
    void invalidCoordinatesAreRejected() {
        UUID r = newRiders(1, 2).get(0);
        for (Map<String, Object> bad : List.of(
                Map.<String, Object>of("lat", 91, "lng", 77),
                Map.<String, Object>of("lat", 12, "lng", 181),
                Map.<String, Object>of("lat", -90.5, "lng", 0),
                Map.<String, Object>of("lng", 77),
                Map.<String, Object>of("lat", 12, "lng", 77, "heading", 361),
                Map.<String, Object>of("lat", 12, "lng", 77, "speed", -1))) {
            as(token(r))
                    .body(bad)
                    .post("/api/riders/{id}/location", r)
                    .then()
                    .statusCode(400)
                    .body("code", equalTo("validation-failed"));
        }
        as(token(r))
                .body("{\"lat\": \"abc\", \"lng\": 1}")
                .post("/api/riders/{id}/location", r)
                .then()
                .statusCode(400);
        assertThat(locator.position(r)).isEmpty();
    }

    @Test
    void nearbyOnlineReturnsRidersSortedByDistance() {
        List<UUID> r = newRiders(4, 2);
        // roughly 111 m per 0.001 deg of latitude: 300 m, 100 m, 200 m north of centre, one ~11 km away
        ping(r.get(0), CENTER.lat() + 0.0027, CENTER.lng());
        ping(r.get(1), CENTER.lat() + 0.0009, CENTER.lng());
        ping(r.get(2), CENTER.lat() + 0.0018, CENTER.lng());
        ping(r.get(3), CENTER.lat() + 0.1, CENTER.lng());

        var near = locator.nearbyOnline(CENTER, 2000, 10);
        assertThat(near).extracting(NearbyRider::riderId).containsExactly(r.get(1), r.get(2), r.get(0));
        assertThat(near.get(0).distanceMeters()).isBetween(95.0, 105.0);
        assertThat(near.get(2).distanceMeters()).isBetween(295.0, 305.0);
        assertThat(near.get(0).position().lat())
                .isCloseTo(CENTER.lat() + 0.0009, org.assertj.core.data.Offset.offset(1e-4));

        assertThat(locator.nearbyOnline(CENTER, 2000, 2))
                .extracting(NearbyRider::riderId)
                .containsExactly(r.get(1), r.get(2));
        assertThat(locator.nearbyOnline(CENTER, 20000, 10)).hasSize(4);
        assertThat(locator.nearbyOnline(new GeoPoint(0, 0), 2000, 10)).isEmpty();
    }

    @Test
    void riderSilentFor60SecondsIsOfflineAndExcluded() {
        List<UUID> r = newRiders(2, 2);
        ping(r.get(0), CENTER.lat(), CENTER.lng());
        clock.advance(Duration.ofSeconds(30));
        ping(r.get(1), CENTER.lat() + 0.001, CENTER.lng());

        clock.advance(Duration.ofSeconds(29));
        assertThat(locator.nearbyOnline(CENTER, 1000, 10)).hasSize(2);
        assertThat(locator.position(r.get(0)).orElseThrow().online()).isTrue();

        clock.advance(Duration.ofSeconds(2)); // rider 0: 61 s silent, rider 1: 31 s
        assertThat(locator.nearbyOnline(CENTER, 1000, 10))
                .extracting(NearbyRider::riderId)
                .containsExactly(r.get(1));
        assertThat(locator.position(r.get(0)).orElseThrow().online()).isFalse();

        String adminToken = tokens().issue(UUID.randomUUID(), Role.ADMIN);
        given().auth()
                .oauth2(adminToken)
                .get("/api/riders/{id}", r.get(0))
                .then()
                .statusCode(200)
                .body("online", equalTo(false))
                .body("last_seen", notNullValue());
        given().auth()
                .oauth2(adminToken)
                .get("/api/riders/{id}", r.get(1))
                .then()
                .statusCode(200)
                .body("online", equalTo(true));
    }

    @Test
    void sweeperRemovesStaleRidersAndPublishesRiderWentOffline() {
        List<UUID> r = newRiders(2, 2);
        ping(r.get(0), CENTER.lat(), CENTER.lng());
        clock.advance(Duration.ofSeconds(40));
        ping(r.get(1), CENTER.lat(), CENTER.lng());
        clock.advance(Duration.ofSeconds(25)); // rider 0 is 65 s silent

        assertThat(sweeper.sweep()).isEqualTo(1);
        assertThat(events.offline).extracting(RiderWentOffline::riderId).containsExactly(r.get(0));
        assertThat(redis.opsForZSet().score("geo:riders", r.get(0).toString())).isNull();
        assertThat(redis.opsForZSet().score("presence:riders", r.get(0).toString()))
                .isNull();
        assertThat(redis.opsForZSet().score("geo:riders", r.get(1).toString())).isNotNull();
        assertThat(sweeper.sweep()).as("idempotent").isZero();

        // last known position survives, flagged offline
        var pos = locator.position(r.get(0)).orElseThrow();
        assertThat(pos.online()).isFalse();
        // coming back is a plain ping
        ping(r.get(0), CENTER.lat(), CENTER.lng());
        assertThat(locator.nearbyOnline(CENTER, 1000, 10)).hasSize(2);
    }

    @Test
    void getRiderShowsLoadPositionAndEnforcesOwnership() {
        List<UUID> r = newRiders(2, 3);
        jdbc.sql("UPDATE rider SET active_load = 1, pending_offers = 1 WHERE id = :id")
                .param("id", r.get(0))
                .update();
        ping(r.get(0), 12.9, 77.5);
        as(token(r.get(0)))
                .get("/api/riders/{id}", r.get(0))
                .then()
                .statusCode(200)
                .body("id", equalTo(r.get(0).toString()))
                .body("capacity", equalTo(3))
                .body("active_load", equalTo(1))
                .body("pending_offers", equalTo(1))
                .body("online", equalTo(true))
                .body("lat", equalTo(12.9f))
                .body("lng", equalTo(77.5f));
        as(token(r.get(0))).get("/api/riders/{id}", r.get(1)).then().statusCode(403);
        as(token(r.get(1)))
                .get("/api/riders/{id}", r.get(1))
                .then()
                .statusCode(200)
                .body("online", equalTo(false))
                .body("lat", nullValue());
        as(tokens().issue(UUID.randomUUID(), Role.ADMIN))
                .get("/api/riders/{id}", UUID.randomUUID())
                .then()
                .statusCode(404);
    }

    @Test
    void outOfOrderPingKeepsPositionButRefreshesPresence() {
        UUID r = newRiders(1, 2).get(0);
        Instant t = Instant.now().minusSeconds(5);
        as(token(r))
                .body(Map.of("lat", 12.0, "lng", 77.0, "ts", t.toString()))
                .post("/api/riders/{id}/location", r)
                .then()
                .statusCode(202);
        clock.advance(Duration.ofSeconds(10));
        as(token(r))
                .body(Map.of("lat", 13.0, "lng", 78.0, "ts", t.minusSeconds(3).toString()))
                .post("/api/riders/{id}/location", r)
                .then()
                .statusCode(202);
        var pos = locator.position(r).orElseThrow();
        assertThat(pos.position().lat()).isEqualTo(12.0);
        assertThat(pos.lastSeen()).isAfter(t.plusSeconds(5));
        assertThat(events.moved).hasSize(1);
    }

    @Test
    void movedEventCarriesActiveOrderIds() {
        UUID r = newRiders(1, 2).get(0);
        UUID order = UUID.randomUUID();
        redis.opsForSet().add("rider:" + r + ":orders", order.toString());
        ping(r, 12.9, 77.5);
        assertThat(events.moved).hasSize(1);
        RiderMoved e = events.moved.get(0);
        assertThat(e.riderId()).isEqualTo(r);
        assertThat(e.position()).isEqualTo(new GeoPoint(12.9, 77.5));
        assertThat(e.activeOrderIds()).containsExactly(order);
    }

    @Test
    void samplingOnlyForRidersWithActiveOrdersAndAtMostEvery30Seconds() {
        List<UUID> r = newRiders(2, 2);
        // rider 1 has an active order; rider 0 does not
        redis.opsForSet().add("rider:" + r.get(1) + ":orders", UUID.randomUUID().toString());
        ping(r.get(0), 12.9, 77.5);
        ping(r.get(1), 12.9, 77.5);
        ping(r.get(1), 12.91, 77.5); // within 30 s: no new sample
        clock.advance(Duration.ofSeconds(31));
        ping(r.get(1), 12.92, 77.5);
        sampler.flush();
        assertThat(sampleCount(r.get(0))).isZero();
        assertThat(sampleCount(r.get(1))).isEqualTo(2);
    }

    private int sampleCount(UUID rider) {
        return jdbc.sql("SELECT count(*) FROM rider_location_sample WHERE rider_id = :id")
                .param("id", rider)
                .query(Integer.class)
                .single();
    }
}
