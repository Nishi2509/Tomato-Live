package com.tomatolive.dispatch.race;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Architecture section 13, race tests 3 and 6: real worker threads, real offer timeouts, a simulated
 * rider fleet that accepts, picks up and delivers over HTTP. A sampler thread checks the invariants
 * every 15 ms for the whole run.
 */
@Tag("slow")
@TestPropertySource(
        properties = {"app.dispatch.workers=8", "app.dispatch.offer-timeout-seconds=2", "app.rate-limit.enabled=false"})
class FleetRaceTests extends RaceTestBase {

    private RiderApp app(double ignoreRate, int maxAcceptDelayMs) {
        RiderApp app = new RiderApp(
                new RiderApp.Http() {
                    @Override
                    public int accept(UUID rider, UUID offer) {
                        return FleetRaceTests.this.accept(rider, offer);
                    }

                    @Override
                    public int status(UUID rider, UUID order, String to) {
                        return setStatus(token(rider, Role.RIDER), order, to);
                    }
                },
                42,
                ignoreRate,
                maxAcceptDelayMs);
        bus.handler = app::onOffer;
        return app;
    }

    /** Samples the invariants on its own thread until stopped; collects violations instead of throwing. */
    private final class Sampler implements AutoCloseable {
        final List<String> violations = new java.util.concurrent.CopyOnWriteArrayList<>();
        final AtomicBoolean running = new AtomicBoolean(true);
        volatile int samples;
        volatile int maxLoadPlusPending;
        private final Thread thread = new Thread(() -> {
            while (running.get()) {
                try {
                    violations.addAll(violations());
                    Integer max = jdbc.sql("SELECT coalesce(max(active_load + pending_offers), 0) FROM rider")
                            .query(Integer.class)
                            .single();
                    maxLoadPlusPending = Math.max(maxLoadPlusPending, max);
                    samples++;
                    Thread.sleep(15);
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    violations.add("sampler failed: " + e);
                }
            }
        });

        Sampler() {
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public void close() throws InterruptedException {
            running.set(false);
            thread.join(2000);
        }
    }

    // --- 3. capacity: 5 riders x 2, 30 orders, 8 workers, auto-accepting riders ---------------------------

    @Test
    void fiveRidersOfCapacityTwoAndThirtyOrdersNeverExceedCapacity() throws Exception {
        List<UUID> riders = ridersAt(2, north(100), north(300), north(500), north(700), north(900));
        try (RiderApp app = app(0.0, 150);
                Sampler sampler = new Sampler()) {
            List<UUID> orders = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                orders.add(readyOrder(north(10.0 * i)));
            }

            await().atMost(Duration.ofSeconds(120))
                    .pollInterval(Duration.ofMillis(200))
                    .untilAsserted(() -> {
                        keepOnline(riders, north(100), north(300), north(500), north(700), north(900));
                        assertThat(count("SELECT count(*) FROM orders WHERE status = 'DELIVERED'"))
                                .isEqualTo(30);
                        // the client-side counter is bumped after the HTTP response, a moment after the DB row
                        assertThat(app.delivered).hasValue(30);
                    });

            assertThat(sampler.violations)
                    .as("invariant violations seen while sampling")
                    .isEmpty();
            assertThat(sampler.samples).isGreaterThan(30);
            assertThat(sampler.maxLoadPlusPending)
                    .as("the riders were really loaded to their limit")
                    .isEqualTo(2);
            assertThat(app.unexpected).hasValue(0);
            assertThat(app.delivered).hasValue(30);
            for (UUID rider : riders) {
                assertThat(counters(rider)).containsExactly(0, 0);
                assertThat(redis.opsForSet().members("rider:" + rider + ":orders"))
                        .isEmpty();
            }
            for (UUID order : orders) {
                assertThat(count("SELECT count(*) FROM assignment WHERE order_id = ? AND status = 'COMPLETED'", order))
                        .isEqualTo(1);
            }
            assertThat(count("SELECT count(*) FROM assignment")).isEqualTo(30);
            assertStatsClean();
            assertBatchingHappened();
            System.out.println("capacity: batchedAccepted="
                    + count("SELECT count(*) FROM offer WHERE batched AND status = 'ACCEPTED'") + " of accepted="
                    + count("SELECT count(*) FROM offer WHERE status = 'ACCEPTED'"));
            System.out.println("capacity: samples=" + sampler.samples + " accepted=" + app.accepted + " late/lost="
                    + app.lateOrLost + " maxLoad+pending=" + sampler.maxLoadPlusPending);
        }
    }

    // --- 6. mini-evaluator: 100 riders, 300 orders over HTTP, 10% ignored, random delays ----------------------

    @Test
    void miniEvaluatorHundredRidersThreeHundredOrders() throws Exception {
        int riderCount = 100;
        Random geo = new Random(7);
        GeoPoint[] positions = new GeoPoint[riderCount];
        for (int i = 0; i < riderCount; i++) {
            positions[i] = new GeoPoint(
                    CENTER.lat() + (geo.nextDouble() - 0.5) * 0.02, CENTER.lng() + (geo.nextDouble() - 0.5) * 0.02);
        }
        List<UUID> riders = ridersAt(2, positions);
        try (RiderApp app = app(0.10, 3000);
                Sampler sampler = new Sampler()) {
            ExecutorService placers = Executors.newFixedThreadPool(8);
            List<Future<UUID>> placed = new ArrayList<>();
            for (int i = 0; i < 300; i++) {
                GeoPoint pickup = new GeoPoint(
                        CENTER.lat() + (geo.nextDouble() - 0.5) * 0.01, CENTER.lng() + (geo.nextDouble() - 0.5) * 0.01);
                placed.add(placers.submit(() -> readyOrder(pickup)));
            }
            List<UUID> orders = new ArrayList<>();
            for (Future<UUID> f : placed) {
                orders.add(f.get());
            }
            placers.shutdown();
            assertThat(orders).hasSize(300);

            // the sampler already checks, at every sample, that every READY order without a rider has a job
            await().atMost(Duration.ofSeconds(150))
                    .pollInterval(Duration.ofMillis(250))
                    .untilAsserted(() -> {
                        keepOnline(riders, positions);
                        assertThat(count("SELECT count(*) FROM orders WHERE status = 'DELIVERED'"))
                                .isEqualTo(300);
                    });

            assertThat(sampler.violations)
                    .as("invariant violations seen while sampling")
                    .isEmpty();
            assertThat(app.unexpected).hasValue(0);
            assertThat(app.delivered).hasValue(300);
            assertThat(app.ignored.get())
                    .as("about 10% of the offers were ignored")
                    .isPositive();
            assertThat(count("SELECT count(*) FROM offer WHERE status = 'EXPIRED'"))
                    .as("ignored offers expired and were re-offered")
                    .isPositive();
            assertThat(count("SELECT count(*) FROM rider WHERE active_load <> 0 OR pending_offers <> 0"))
                    .isZero();
            assertThat(count("SELECT count(*) FROM assignment WHERE status = 'COMPLETED'"))
                    .isEqualTo(300);
            assertThat(count("SELECT count(DISTINCT order_id) FROM assignment")).isEqualTo(300);
            assertThat(count("SELECT count(*) FROM dispatch_job WHERE status = 'PENDING'"))
                    .isZero();
            assertStatsClean();
            assertBatchingHappened();
            System.out.println("mini-evaluator: batchedAccepted="
                    + count("SELECT count(*) FROM offer WHERE batched AND status = 'ACCEPTED'") + " of accepted="
                    + count("SELECT count(*) FROM offer WHERE status = 'ACCEPTED'"));
            System.out.println("mini-evaluator: samples=" + sampler.samples + " offers="
                    + count("SELECT count(*) FROM offer") + " expired="
                    + count("SELECT count(*) FROM offer WHERE status = 'EXPIRED'") + " accepted=" + app.accepted
                    + " late/lost=" + app.lateOrLost + " ignored=" + app.ignored + " maxLoad+pending="
                    + sampler.maxLoadPlusPending);
        }
    }

    private void assertStatsClean() {
        given().header("Authorization", "Bearer " + adminToken)
                .get("http://localhost:" + port + "/api/admin/dispatch/stats")
                .then()
                .statusCode(200)
                .body("double_assignments", equalTo(0))
                .body("riders_over_capacity", equalTo(0));
    }

    /** With BATCHING_ENABLED=false (the regression run) no offer may be batched; otherwise some must. */
    private void assertBatchingHappened() {
        long batched = count("SELECT count(*) FROM offer WHERE batched AND status = 'ACCEPTED'");
        if ("false".equalsIgnoreCase(System.getenv("BATCHING_ENABLED"))) {
            assertThat(batched).as("batching is off").isZero();
        } else {
            assertThat(batched)
                    .as("batched offers that were accepted (batching really happened)")
                    .isPositive();
        }
    }
}
