package com.tomatolive.dispatch.batching;

import static io.restassured.RestAssured.given;

import com.tomatolive.dispatch.application.DispatchEngine;
import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.rider.RiderProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Real Postgres and Redis, no worker threads (the tests drive the engine), clean state per test. */
abstract class BatchingTestBase extends IntegrationTest {

    static final GeoPoint CENTER = new GeoPoint(12.9716, 77.5946);
    static final GeoPoint DROP = new GeoPoint(12.9900, 77.6100);
    static final String CELL = Geohash.cell(CENTER);

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    ApplicationContext ctx;

    @Autowired
    DispatchEngine engine;

    UUID customer;
    UUID restaurant;
    String adminToken;

    @BeforeEach
    void resetState() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(100))
                .ignoreExceptions()
                .until(() -> {
                    tx.executeWithoutResult(s -> {
                        jdbc.sql("UPDATE dispatch_job SET status = 'DONE'").update();
                        for (String table : List.of(
                                "assignment",
                                "offer",
                                "dispatch_job",
                                "delay_classification",
                                "order_status_history",
                                "order_item",
                                "idempotency_key",
                                "orders",
                                "rider_location_sample",
                                "rider")) {
                            jdbc.sql("DELETE FROM " + table).update();
                        }
                    });
                    return true;
                });
        redis.execute((org.springframework.data.redis.core.RedisCallback<Void>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        customer = ctx.getBean(ActorProvisioning.class)
                .createCustomers(List.of(new GeoPoint(12.98, 77.60)))
                .get(0);
        restaurant = ctx.getBean(ActorProvisioning.class)
                .createRestaurants(List.of(CENTER))
                .get(0);
        adminToken = token(UUID.randomUUID(), Role.ADMIN);
    }

    String token(UUID id, Role role) {
        return ctx.getBean(TokenIssuer.class).issue(id, role);
    }

    static GeoPoint north(GeoPoint from, double meters) {
        return new GeoPoint(from.lat() + meters / 111_000.0, from.lng());
    }

    List<UUID> ridersAt(int capacity, GeoPoint... positions) {
        List<UUID> ids = ctx.getBean(ActorProvisioning.class).createRiderUsers(positions.length);
        RiderProvisioning riders = ctx.getBean(RiderProvisioning.class);
        riders.createRiders(ids, capacity);
        riders.placeOnline(ids, List.of(positions));
        return ids;
    }

    /** A READY order (through the real endpoint, which enqueues its job). */
    UUID readyOrder(GeoPoint pickup, GeoPoint drop) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, restaurant_id, status, payment_status, total,
                                    pickup_lat, pickup_lng, drop_lat, drop_lng, cell, prep_minutes, paid_at, accepted_at)
                VALUES (:id, :c, :r, 'ACCEPTED', 'PAID', 250, :plat, :plng, :dlat, :dlng, :cell, 15, now(), now())
                """)
                .param("id", id)
                .param("c", customer)
                .param("r", restaurant)
                .param("plat", pickup.lat())
                .param("plng", pickup.lng())
                .param("dlat", drop.lat())
                .param("dlng", drop.lng())
                .param("cell", CELL)
                .update();
        setStatus(id, "READY");
        return id;
    }

    void setStatus(UUID order, String status) {
        given().header("Authorization", "Bearer " + adminToken)
                .contentType(ContentType.JSON)
                .body(Map.of("status", status))
                .post("/api/orders/{id}/status", order)
                .then()
                .statusCode(200);
    }

    /** The single open or latest offer of an order: offer id. */
    UUID offerOf(UUID order) {
        return jdbc.sql("SELECT id FROM offer WHERE order_id = :id ORDER BY created_at DESC LIMIT 1")
                .param("id", order)
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    Boolean batchedFlag(UUID offer) {
        return jdbc.sql("SELECT batched FROM offer WHERE id = :id")
                .param("id", offer)
                .query(Boolean.class)
                .single();
    }

    UUID offerRider(UUID offer) {
        return jdbc.sql("SELECT rider_id FROM offer WHERE id = :id")
                .param("id", offer)
                .query(UUID.class)
                .single();
    }

    int[] counters(UUID rider) {
        return jdbc.sql("SELECT active_load, pending_offers FROM rider WHERE id = :id")
                .param("id", rider)
                .query((rs, n) -> new int[] {rs.getInt(1), rs.getInt(2)})
                .single();
    }

    void drain() {
        for (int i = 0; i < 100 && engine.runOnce(); i++) {
            // keep going
        }
    }

    String route(UUID rider) {
        return redis.opsForValue().get("rider:" + rider + ":route");
    }
}
