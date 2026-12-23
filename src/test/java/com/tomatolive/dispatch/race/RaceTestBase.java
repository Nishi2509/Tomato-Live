package com.tomatolive.dispatch.race;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.tomatolive.dispatch.OfferCreated;
import com.tomatolive.dispatch.application.DispatchEngine;
import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.rider.RiderProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Fixtures of the G1 race tests: real Postgres and Redis, real HTTP, clean tables per test. After
 * each test the job-failure and constraint-violation counters must not have moved and no
 * "deadlock detected" may have been logged (a deadlock is not a wrong state because Postgres aborts
 * one side, but it is a delay and means the lock order was broken, so it fails the test).
 */
@Import(RaceTestBase.TestBeans.class)
abstract class RaceTestBase extends IntegrationTest {

    static final GeoPoint CENTER = new GeoPoint(12.9716, 77.5946);

    /** Forwards the committed OfferCreated events to the test's "rider app". */
    static class OfferBus {
        volatile Consumer<OfferCreated> handler = e -> {};

        @EventListener
        void on(OfferCreated e) {
            handler.accept(e);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {
        @Bean
        OfferBus offerBus() {
            return new OfferBus();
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
    MeterRegistry meters;

    @Autowired
    OfferBus bus;

    final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    UUID customer;
    UUID restaurant;
    String adminToken;
    private double failuresBefore;
    private double violationsBefore;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void resetState() {
        bus.handler = e -> {};
        cleanDatabase();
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
        failuresBefore = meters.counter("dispatch.job.failures").count();
        violationsBefore = meters.counter("dispatch.constraint_violations").count();
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(logs);
    }

    @AfterEach
    void assertNoFailures() {
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
        long deadlocks = logs.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.WARN))
                .filter(e -> e.getFormattedMessage().contains("deadlock detected")
                        || (e.getThrowableProxy() != null
                                && ThrowableProxyUtil.asString(e.getThrowableProxy())
                                        .contains("deadlock detected")))
                .count();
        assertThat(deadlocks).as("'deadlock detected' log events").isZero();
        assertThat(meters.counter("dispatch.job.failures").count() - failuresBefore)
                .as("dispatch.job.failures")
                .isZero();
        assertThat(meters.counter("dispatch.constraint_violations").count() - violationsBefore)
                .as("dispatch.constraint_violations")
                .isZero();
    }

    /** Workers may still be finishing a transaction from the previous test: retry until the deletes go through. */
    void cleanDatabase() {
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
    }

    String token(UUID id, Role role) {
        return ctx.getBean(TokenIssuer.class).issue(id, role);
    }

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

    /** Refreshes presence (a ping), so a long test never sees its riders swept offline. */
    void keepOnline(List<UUID> riders, GeoPoint... positions) {
        ctx.getBean(RiderProvisioning.class).placeOnline(riders, List.of(positions));
    }

    UUID acceptedOrder(GeoPoint pickup) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, restaurant_id, status, payment_status, total,
                                    pickup_lat, pickup_lng, drop_lat, drop_lng, cell, prep_minutes, paid_at, accepted_at)
                VALUES (:id, :c, :r, 'ACCEPTED', 'PAID', 250, :plat, :plng, 12.99, 77.61, 'tdr1v', 15, now(), now())
                """)
                .param("id", id)
                .param("c", customer)
                .param("r", restaurant)
                .param("plat", pickup.lat())
                .param("plng", pickup.lng())
                .update();
        return id;
    }

    /** ACCEPTED order moved to READY through the real endpoint, which enqueues the dispatch job. */
    UUID readyOrder(GeoPoint pickup) {
        UUID id = acceptedOrder(pickup);
        assertThat(setStatus(adminToken, id, "READY")).isEqualTo(200);
        return id;
    }

    int setStatus(String token, UUID order, String to) {
        return post(token, "/api/orders/" + order + "/status", "{\"status\":\"" + to + "\"}");
    }

    int accept(UUID rider, UUID offer) {
        return post(token(rider, Role.RIDER), "/api/riders/" + rider + "/offers/" + offer + "/accept", "");
    }

    /** Status code of a POST; a transport problem is an error, not a status. */
    int post(String token, String path, String body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    UUID pendingOffer(UUID order) {
        return jdbc.sql("SELECT id FROM offer WHERE order_id = :id AND status = 'PENDING'")
                .param("id", order)
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    List<Integer> counters(UUID rider) {
        return jdbc.sql("SELECT active_load, pending_offers FROM rider WHERE id = :id")
                .param("id", rider)
                .query((rs, n) -> List.of(rs.getInt(1), rs.getInt(2)))
                .single();
    }

    int count(String sql, Object... params) {
        var spec = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) {
            spec = spec.param(params[i]);
        }
        return spec.query(Integer.class).single();
    }

    /** Runs the engine by hand until it reports idle (workers=0 contexts). */
    void drain() {
        for (int i = 0; i < 100 && engine.runOnce(); i++) {
            // keep going
        }
    }

    /**
     * The invariants of ADR-0008, each in ONE statement so it sees one consistent snapshot even
     * while workers write. Returns a description of every violation found (empty when all hold).
     */
    List<String> violations() {
        List<String> found = new java.util.ArrayList<>();
        jdbc.sql("""
                SELECT r.id || ' load=' || r.active_load || ' pending=' || r.pending_offers || ' cap=' || r.capacity
                  FROM rider r
                 WHERE r.active_load + r.pending_offers > r.capacity
                    OR r.pending_offers <> (SELECT count(*) FROM offer f WHERE f.rider_id = r.id AND f.status = 'PENDING')
                    OR r.active_load <> (SELECT count(*) FROM assignment a WHERE a.rider_id = r.id AND a.status = 'ACTIVE')
                """).query(String.class).list().forEach(s -> found.add("rider counters: " + s));
        jdbc.sql("""
                SELECT order_id || ' x' || count(*) FROM offer WHERE status = 'PENDING'
                 GROUP BY order_id HAVING count(*) > 1
                """).query(String.class).list().forEach(s -> found.add("two PENDING offers: " + s));
        jdbc.sql("""
                SELECT order_id || ' x' || count(*) FROM assignment WHERE status IN ('ACTIVE', 'COMPLETED')
                 GROUP BY order_id HAVING count(*) > 1
                """).query(String.class).list().forEach(s -> found.add("two assignments: " + s));
        jdbc.sql("""
                SELECT o.id || '' FROM orders o
                 WHERE o.status = 'READY' AND o.rider_id IS NULL
                   AND NOT EXISTS (SELECT 1 FROM dispatch_job j WHERE j.order_id = o.id AND j.status = 'PENDING')
                """)
                .query(String.class)
                .list()
                .forEach(s -> found.add("READY order without rider and without a job: " + s));
        return found;
    }
}
