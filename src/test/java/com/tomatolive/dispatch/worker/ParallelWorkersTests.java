package com.tomatolive.dispatch.worker;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.tomatolive.shared.geo.GeoPoint;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 8 worker threads, 50 READY orders, 20 riders with capacity 2 (40 slots), nobody ever accepts. The
 * 2 s offer timeout makes offers expire and move on while the invariants are sampled, so the
 * claim, expiry, re-offer and capacity paths all race each other for real.
 */
class ParallelWorkersTests extends LiveDispatchBase {

    private static final int ORDERS = 50;
    private static final int RIDERS = 20;
    private static final int CAPACITY = 2;

    @Autowired
    MeterRegistry meters;

    @Test
    void parallelWorkersNeverDoubleOfferOrOverbookARider() {
        GeoPoint[] positions = new GeoPoint[RIDERS];
        for (int i = 0; i < RIDERS; i++) {
            positions[i] = north(100.0 * (i + 1));
        }
        List<UUID> riders = ridersAt(CAPACITY, positions);
        for (int i = 0; i < ORDERS; i++) {
            readyOrder(north(25.0 * i));
        }

        List<Integer> pendingSamples = new ArrayList<>();
        Instant until = Instant.now().plus(Duration.ofSeconds(10));
        int samples = 0;
        while (Instant.now().isBefore(until)) {
            assertInvariants();
            pendingSamples.add(jdbc.sql("SELECT count(*) FROM offer WHERE status = 'PENDING'")
                    .query(Integer.class)
                    .single());
            samples++;
            sleep(40);
        }
        assertInvariants();

        // every slot was taken at some point: 50 orders compete for 40 slots
        assertThat(java.util.Collections.max(pendingSamples)).isEqualTo(RIDERS * CAPACITY);
        assertThat(samples).isGreaterThan(50);
        int offerRows =
                jdbc.sql("SELECT count(*) FROM offer").query(Integer.class).single();
        int expired = jdbc.sql("SELECT count(*) FROM offer WHERE status = 'EXPIRED'")
                .query(Integer.class)
                .single();
        assertThat(expired)
                .as("offers expired and were re-offered while sampling")
                .isPositive();
        assertThat(offerRows).isGreaterThan(RIDERS * CAPACITY);
        assertThat(riders).hasSize(RIDERS);

        // nobody was ever promised more than they can carry, and nothing was assigned
        assertThat(jdbc.sql("SELECT count(*) FROM assignment")
                        .query(Integer.class)
                        .single())
                .isZero();
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/admin/dispatch/stats")
                .then()
                .statusCode(200)
                .body("double_assignments", equalTo(0))
                .body("riders_over_capacity", equalTo(0));

        // each order keeps its job until somebody accepts: none was dropped
        assertThat(jdbc.sql("SELECT count(*) FROM dispatch_job WHERE status = 'PENDING'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(ORDERS);
        // no iteration failed: a deadlock between two workers would show up as a job failure
        System.out.println("parallel-workers failures="
                + meters.counter("dispatch.job.failures").count() + " violations="
                + meters.counter("dispatch.constraint_violations").count());
        assertThat(meters.counter("dispatch.job.failures").count())
                .as("job failures (deadlocks)")
                .isZero();
        assertThat(meters.counter("dispatch.constraint_violations").count()).isZero();
        System.out.println("parallel-workers: samples=" + samples + " maxPending="
                + pendingSamples.stream().max(Integer::compare).orElse(0) + " offerRows=" + offerRows + " expired="
                + expired);
    }

    @Test
    void everyOrderIsOfferedOnceSlotsFreeUp() {
        // 6 riders x 2 slots = 12 slots for 12 orders: each order must end with exactly one live offer at some point
        ridersAt(CAPACITY, north(100), north(200), north(300), north(400), north(500), north(600));
        List<UUID> orders = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            orders.add(readyOrder(north(10.0 * i)));
        }

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertInvariants();
            assertThat(jdbc.sql("SELECT count(*) FROM offer WHERE status = 'PENDING'")
                            .query(Integer.class)
                            .single())
                    .isEqualTo(12);
        });
        for (UUID order : orders) {
            assertThat(jdbc.sql("SELECT count(*) FROM offer WHERE order_id = :id AND status = 'PENDING'")
                            .param("id", order)
                            .query(Integer.class)
                            .single())
                    .isLessThanOrEqualTo(1);
        }
    }

    /** One statement each, so each sees one consistent snapshot of committed data. */
    private void assertInvariants() {
        assertThat(jdbc.sql("SELECT order_id FROM offer WHERE status = 'PENDING' GROUP BY order_id HAVING count(*) > 1")
                        .query(UUID.class)
                        .list())
                .as("orders with two PENDING offers")
                .isEmpty();
        assertThat(jdbc.sql("""
                        SELECT r.id FROM rider r
                         WHERE r.active_load + r.pending_offers > r.capacity
                            OR r.pending_offers <> (SELECT count(*) FROM offer f
                                                     WHERE f.rider_id = r.id AND f.status = 'PENDING')
                        """).query(UUID.class).list())
                .as("riders over capacity, or whose counter differs from their real PENDING offers")
                .isEmpty();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
