package com.tomatolive.tracking.sse;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

/**
 * Regression for the connection-pool deadlock: 50 concurrent creates and status changes (more threads than
 * the pool has connections) with tracking subscribers attached must finish with no 5xx. The tracking
 * listeners used to ask for a second connection while the request still held its own.
 */
@Timeout(120)
class TrackLoadTests extends TrackTestBase {

    private static final int N = 50;

    @Autowired
    JsonMapper mapper;

    @Test
    void concurrentCreatesAndStatusChangesWithSubscribersDoNotExhaustThePool() throws Exception {
        List<UUID> customers = ctx.getBean(ActorProvisioning.class)
                .createCustomers(java.util.Collections.nCopies(N, new GeoPoint(12.98, 77.60)));
        ExecutorService pool = Executors.newFixedThreadPool(N);
        List<SseClient> watchers = new ArrayList<>();
        try {
            // phase 1: 50 creates at once
            List<Callable<String>> creates = new ArrayList<>();
            for (UUID c : customers) {
                creates.add(() -> create(c));
            }
            List<String> orders = run(pool, creates);

            // subscribers on some of the orders, then 50 cancellations at once (each publishes status and end)
            for (String id : orders.subList(0, 10)) {
                watchers.add(follow(UUID.fromString(id), adminToken));
            }
            for (SseClient w : watchers) {
                assertThat(w.next(java.time.Duration.ofSeconds(10)).name()).isEqualTo("snapshot");
            }
            List<Callable<String>> cancels = new ArrayList<>();
            for (String id : orders) {
                cancels.add(() -> {
                    assertThat(setStatus(UUID.randomUUID(), Role.ADMIN, UUID.fromString(id), "CANCELLED"))
                            .isEqualTo(200);
                    return id;
                });
            }
            run(pool, cancels);

            for (SseClient w : watchers) {
                assertThat(w.until("end", java.time.Duration.ofSeconds(10))).isNotEmpty();
            }
        } finally {
            watchers.forEach(SseClient::close);
            pool.shutdownNow();
        }
        awaitNoConnections();
    }

    private String create(UUID customerId) throws Exception {
        String body = mapper.writeValueAsString(Map.of(
                "restaurant_id",
                restaurant.toString(),
                "items",
                List.of(Map.of("item_id", UUID.randomUUID().toString(), "quantity", 1, "price", 100))));
        HttpResponse<String> r = http.send(
                HttpRequest.newBuilder(URI.create(url("/api/orders")))
                        .header("Authorization", "Bearer " + token(customerId, Role.CUSTOMER))
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", "load-" + UUID.randomUUID())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return mapper.readTree(r.body()).path("id").asString();
    }

    private static <T> List<T> run(ExecutorService pool, List<Callable<T>> jobs) throws Exception {
        List<Future<T>> futures = pool.invokeAll(jobs);
        List<T> out = new ArrayList<>();
        for (Future<T> f : futures) {
            out.add(f.get(90, TimeUnit.SECONDS));
        }
        return out;
    }
}
