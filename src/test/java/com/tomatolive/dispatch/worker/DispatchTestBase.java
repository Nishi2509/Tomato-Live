package com.tomatolive.dispatch.worker;

import static io.restassured.RestAssured.given;

import com.tomatolive.dispatch.OfferCreated;
import com.tomatolive.dispatch.OfferExpired;
import com.tomatolive.dispatch.application.Candidate;
import com.tomatolive.dispatch.application.CandidatePolicy;
import com.tomatolive.dispatch.application.DispatchContext;
import com.tomatolive.dispatch.application.DispatchEngine;
import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.rider.RiderProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Shared fixtures: real Postgres and Redis, clean tables per test, orders READY through the real HTTP endpoint. */
@Import(DispatchTestBase.TestBeans.class)
abstract class DispatchTestBase extends IntegrationTest {

    static final GeoPoint CENTER = new GeoPoint(12.9716, 77.5946);
    static final String POISON_CELL = "poison";

    /** Records the after-commit events. */
    @Component
    static class Recorder {
        final List<OfferCreated> created = new CopyOnWriteArrayList<>();
        final List<OfferExpired> expired = new CopyOnWriteArrayList<>();
        final List<com.tomatolive.dispatch.RiderAssigned> assigned = new CopyOnWriteArrayList<>();

        @EventListener
        void on(OfferCreated e) {
            created.add(e);
        }

        @EventListener
        void on(OfferExpired e) {
            expired.add(e);
        }

        @EventListener
        void on(com.tomatolive.dispatch.RiderAssigned e) {
            assigned.add(e);
        }
    }

    /** Nearest first like the default, but an order in the poison cell blows up (a bad job). */
    static class PoisonablePolicy implements CandidatePolicy {
        @Override
        public List<Candidate> rank(DispatchContext context, List<Candidate> eligible) {
            if (POISON_CELL.equals(context.cell())) {
                throw new IllegalStateException("poison job");
            }
            return eligible.stream()
                    .sorted(Comparator.comparingDouble(Candidate::distanceMeters))
                    .toList();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        Recorder recorder() {
            return new Recorder();
        }

        @Bean
        @Primary
        CandidatePolicy poisonablePolicy() {
            return new PoisonablePolicy();
        }
    }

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

    @Autowired
    Recorder recorder;

    UUID customer;
    UUID restaurant;
    String adminToken;

    @BeforeEach
    void resetState() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        cleanDatabase();
        redis.execute((org.springframework.data.redis.core.RedisCallback<Void>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
        recorder.created.clear();
        recorder.expired.clear();
        recorder.assigned.clear();
        customer = ctx.getBean(ActorProvisioning.class)
                .createCustomers(List.of(new GeoPoint(12.98, 77.60)))
                .get(0);
        restaurant = ctx.getBean(ActorProvisioning.class)
                .createRestaurants(List.of(CENTER))
                .get(0);
        adminToken = token(UUID.randomUUID(), Role.ADMIN);
    }

    /**
     * Workers may still be finishing a transaction from the previous test, so stop them from
     * claiming anything (jobs DONE) and retry until the delete sequence goes through.
     */
    void cleanDatabase() {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .pollInterval(java.time.Duration.ofMillis(100))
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
    }

    String token(UUID id, Role role) {
        return ctx.getBean(TokenIssuer.class).issue(id, role);
    }

    /** {@code meters} north of the city centre (1 degree of latitude is about 111 km). */
    static GeoPoint north(double meters) {
        return new GeoPoint(CENTER.lat() + meters / 111_000.0, CENTER.lng());
    }

    /** A rider with the given capacity, online at {@code position}. */
    UUID riderAt(GeoPoint position, int capacity) {
        return ridersAt(capacity, position).get(0);
    }

    List<UUID> ridersAt(int capacity, GeoPoint... positions) {
        List<UUID> ids = ctx.getBean(ActorProvisioning.class).createRiderUsers(positions.length);
        RiderProvisioning riders = ctx.getBean(RiderProvisioning.class);
        riders.createRiders(ids, capacity);
        riders.placeOnline(ids, List.of(positions));
        return ids;
    }

    /** An order that was just accepted and paid (not READY yet). */
    UUID acceptedOrder(GeoPoint pickup, String cell) {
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
                .param("cell", cell)
                .update();
        return id;
    }

    /** Marks the order READY through the real endpoint, which enqueues the dispatch job. */
    UUID readyOrder(GeoPoint pickup) {
        UUID id = acceptedOrder(pickup, "tdr1v");
        markReady(id);
        return id;
    }

    void markReady(UUID orderId) {
        given().header("Authorization", "Bearer " + adminToken)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "READY"))
                .post("/api/orders/{id}/status", orderId)
                .then()
                .statusCode(200);
    }

    /** "riderId:STATUS" per offer of the order, oldest first. */
    List<String> offersOf(UUID orderId) {
        return jdbc.sql("SELECT rider_id || ':' || status FROM offer WHERE order_id = :id ORDER BY created_at, id")
                .param("id", orderId)
                .query(String.class)
                .list();
    }

    UUID pendingOfferRider(UUID orderId) {
        return jdbc.sql("SELECT rider_id FROM offer WHERE order_id = :id AND status = 'PENDING'")
                .param("id", orderId)
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    /** {active_load, pending_offers} */
    List<Integer> counters(UUID rider) {
        return jdbc.sql("SELECT active_load, pending_offers FROM rider WHERE id = :id")
                .param("id", rider)
                .query((rs, n) -> List.of(rs.getInt(1), rs.getInt(2)))
                .single();
    }

    String jobResult(UUID orderId) {
        return jdbc.sql("SELECT status || '/' || COALESCE(last_result, '-') FROM dispatch_job WHERE order_id = :id")
                .param("id", orderId)
                .query(String.class)
                .single();
    }

    int jobCount(UUID orderId) {
        return jdbc.sql("SELECT count(*) FROM dispatch_job WHERE order_id = :id")
                .param("id", orderId)
                .query(Integer.class)
                .single();
    }

    List<UUID> liveOfferOrders(UUID rider) {
        return given()
                .header("Authorization", "Bearer " + token(rider, Role.RIDER))
                .get("/api/riders/{id}/offers", rider)
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList("offers.order_id", String.class)
                .stream()
                .map(UUID::fromString)
                .toList();
    }

    /** Runs the engine until it reports idle (a handful of iterations at most). */
    void drain() {
        for (int i = 0; i < 100 && engine.runOnce(); i++) {
            // keep going
        }
    }
}
