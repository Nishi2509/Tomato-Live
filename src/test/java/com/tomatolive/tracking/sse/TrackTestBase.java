package com.tomatolive.tracking.sse;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real Postgres, Redis and HTTP, with the real dispatch workers (the test profile runs two). The heartbeat is
 * fast so a test sees it within a second.
 */
@TestPropertySource(
        properties = {"app.rate-limit.enabled=false", "app.tracking.heartbeat-ms=200", "app.tracking.reconcile-ms=300"})
abstract class TrackTestBase extends IntegrationTest {

    static final GeoPoint CENTER = new GeoPoint(12.9716, 77.5946);
    /** Where every test order is delivered to (see {@link #insertOrder}). */
    static final GeoPoint DROP = new GeoPoint(12.99, 77.61);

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
    MeterRegistry meters;

    final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    UUID customer;
    UUID restaurant;
    String adminToken;

    @BeforeEach
    void resetState() {
        // streams of the previous test close asynchronously; start from a quiet hub so gauge assertions are exact
        awaitNoConnections();
        cleanDatabase();
        redis.execute((RedisCallback<Void>) c -> {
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

    void cleanDatabase() {
        Awaitility.await()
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

    String url(String path) {
        return "http://localhost:" + port + path;
    }

    static GeoPoint north(double meters) {
        return new GeoPoint(CENTER.lat() + meters / 111_000.0, CENTER.lng());
    }

    UUID riderAt(GeoPoint position) {
        List<UUID> ids = ctx.getBean(ActorProvisioning.class).createRiderUsers(1);
        RiderProvisioning riders = ctx.getBean(RiderProvisioning.class);
        riders.createRiders(ids, 2);
        riders.placeOnline(ids, List.of(position));
        return ids.get(0);
    }

    /** A paid order for {@link #customer}; with a rider the status must be READY, PICKED_UP, DELIVERED or CANCELLED. */
    UUID insertOrder(String status, UUID rider) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, restaurant_id, rider_id, status, payment_status, total,
                                    pickup_lat, pickup_lng, drop_lat, drop_lng, cell, prep_minutes, paid_at, accepted_at)
                VALUES (:id, :c, :r, :rider, :status, 'PAID', 250, :plat, :plng, :dlat, :dlng, 'tdr1v', 15, now(), now())
                """)
                .param("id", id)
                .param("c", customer)
                .param("r", restaurant)
                .param("rider", rider)
                .param("status", status)
                .param("plat", CENTER.lat())
                .param("plng", CENTER.lng())
                .param("dlat", DROP.lat())
                .param("dlng", DROP.lng())
                .update();
        return id;
    }

    /** ACCEPTED order moved to READY through the real endpoint, which enqueues the dispatch job. */
    UUID readyOrder() {
        UUID id = insertOrder("ACCEPTED", null);
        assertThat(post(adminToken, "/api/orders/" + id + "/status", "{\"status\":\"READY\"}"))
                .isEqualTo(200);
        // tracking handles the READY event on its own thread: let its status and eta events (sequence 1 and 2) be
        // published before a test connects, or they would arrive in that test's stream
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .until(() -> "2".equals(redis.opsForValue().get("order:" + id + ":seq")));
        return id;
    }

    /** Waits for the dispatch workers to offer the order, then accepts the offer as {@code rider}. */
    void assign(UUID order, UUID rider) {
        UUID offer = Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .until(
                        () -> jdbc.sql("SELECT id FROM offer WHERE order_id = :id AND status = 'PENDING'")
                                .param("id", order)
                                .query(UUID.class)
                                .optional()
                                .orElse(null),
                        java.util.Objects::nonNull);
        assertThat(post(token(rider, Role.RIDER), "/api/riders/" + rider + "/offers/" + offer + "/accept", ""))
                .isEqualTo(200);
    }

    int setStatus(UUID actor, Role role, UUID order, String to) {
        return post(token(actor, role), "/api/orders/" + order + "/status", "{\"status\":\"" + to + "\"}");
    }

    int ping(UUID rider, GeoPoint at, Instant ts) {
        return post(
                token(rider, Role.RIDER),
                "/api/riders/" + rider + "/location",
                "{\"lat\":" + at.lat() + ",\"lng\":" + at.lng() + ",\"ts\":\"" + ts + "\"}");
    }

    int post(String token, String path, String body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url(path)))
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

    SseClient follow(UUID order, String bearer) throws Exception {
        return SseClient.connect(http, url("/api/orders/" + order + "/track"), bearer, Map.of());
    }

    /** The snapshot is sent right away, but the Redis subscription completes asynchronously: wait for it. */
    void awaitSubscribed(UUID order) {
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> subscribers(order) >= 1);
    }

    /** PUBSUB NUMSUB for the order's channel (through a script: the connection has no typed command for it). */
    long subscribers(UUID order) {
        List<?> reply = redis.execute((RedisCallback<List<?>>) c -> c.scriptingCommands()
                .eval(
                        "return redis.call('PUBSUB', 'NUMSUB', ARGV[1])".getBytes(),
                        org.springframework.data.redis.connection.ReturnType.MULTI,
                        0,
                        TrackBroadcaster.channel(order).getBytes()));
        return ((Number) reply.get(1)).longValue();
    }

    double connectionsGauge() {
        return meters.get("sse.connections").gauge().value();
    }

    void awaitNoConnections() {
        Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> connectionsGauge() == 0.0);
    }
}
