package com.tomatolive.dispatch.surge;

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
abstract class SurgeTestBase extends IntegrationTest {

    static final GeoPoint CENTER = new GeoPoint(12.9716, 77.5946);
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

    /** {@code meters} north of the city centre (1 degree of latitude is about 111 km). */
    static GeoPoint north(double meters) {
        return new GeoPoint(CENTER.lat() + meters / 111_000.0, CENTER.lng());
    }

    List<UUID> ridersAt(int capacity, GeoPoint... positions) {
        List<UUID> ids = ctx.getBean(ActorProvisioning.class).createRiderUsers(positions.length);
        RiderProvisioning riders = ctx.getBean(RiderProvisioning.class);
        riders.createRiders(ids, capacity);
        riders.placeOnline(ids, List.of(positions));
        return ids;
    }

    /** An order in the surge cell, moved to READY through the real endpoint (which enqueues its job). */
    UUID readyOrder(GeoPoint pickup) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, restaurant_id, status, payment_status, total,
                                    pickup_lat, pickup_lng, drop_lat, drop_lng, cell, prep_minutes, paid_at, accepted_at)
                VALUES (:id, :c, :r, 'ACCEPTED', 'PAID', 250, :plat, :plng, 12.99, 77.61, :cell, 15, now(), now())
                """)
                .param("id", id)
                .param("c", customer)
                .param("r", restaurant)
                .param("plat", pickup.lat())
                .param("plng", pickup.lng())
                .param("cell", CELL)
                .update();
        given().header("Authorization", "Bearer " + adminToken)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "READY"))
                .post("/api/orders/{id}/status", id)
                .then()
                .statusCode(200);
        return id;
    }

    /** "riderId:level" of the offers of an order, oldest first. */
    List<String> offersOf(UUID order) {
        return jdbc.sql("SELECT rider_id || ':' || coalesce(surge_level, '-') FROM offer"
                        + " WHERE order_id = :id ORDER BY created_at, id")
                .param("id", order)
                .query(String.class)
                .list();
    }

    void drain() {
        for (int i = 0; i < 100 && engine.runOnce(); i++) {
            // keep going
        }
    }
}
