package com.tomatolive.dispatch.race;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Architecture section 13, race tests 1, 2 and 5. No worker threads: the tests drive the engine
 * themselves, so the only concurrency is the one the test creates on purpose.
 */
@TestPropertySource(
        properties = {"app.dispatch.workers=0", "app.dispatch.offer-timeout-seconds=30", "app.rate-limit.enabled=false"
        })
class AcceptRaceTests extends RaceTestBase {

    private static final int ACCEPTORS = 50;

    // --- 1. the same offer, 50 concurrent accepts ---------------------------------------------------

    @RepeatedTest(10)
    void fiftyConcurrentAcceptsOfOneOfferHaveExactlyOneWinner() throws Exception {
        UUID rider = ridersAt(2, north(100)).get(0);
        UUID order = readyOrder(CENTER);
        drain();
        UUID offer = pendingOffer(order);
        assertThat(offer).isNotNull();

        List<Integer> statuses = runConcurrently(ACCEPTORS, i -> accept(rider, offer));

        assertThat(statuses).filteredOn(s -> s == 200).as("winners").hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 409 || s == 410).as("losers").hasSize(ACCEPTORS - 1);
        assertThat(count("SELECT count(*) FROM assignment WHERE order_id = ? AND status = 'ACTIVE'", order))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM assignment")).isEqualTo(1);
        assertThat(counters(rider)).as("active_load, pending_offers").containsExactly(1, 0);
        assertThat(count("SELECT count(*) FROM offer WHERE status = 'ACCEPTED'"))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM orders WHERE id = ? AND rider_id = ?", order, rider))
                .isEqualTo(1);
        assertThat(redis.opsForSet().members("rider:" + rider + ":orders")).containsExactly(order.toString());
        assertThat(violations()).isEmpty();
    }

    // --- 2. accept against the expiry, at the boundary -------------------------------------------------

    /**
     * 50 iterations. Each one: an offer that expires 250 ms from now (DB clock). A rider thread fires
     * the accept at expiry + a random -25..+5 ms, a worker thread polls the engine across the same
     * boundary, so sometimes the accept wins and sometimes the expiry does. Either way exactly one of
     * the two outcomes must hold; never both, never neither.
     */
    @Tag("slow")
    @Test
    void acceptAndExpiryAtTheBoundaryNeverBothHappen() throws Exception {
        List<UUID> riders = ridersAt(2, north(100), north(400));
        UUID near = riders.get(0);
        UUID far = riders.get(1);
        int accepted = 0;
        int expired = 0;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 50; i++) {
                keepOnline(riders, north(100), north(400));
                UUID order = readyOrder(CENTER);
                drain();
                UUID offer = pendingOffer(order);
                assertThat(offer).as("iteration %d: first offer", i).isNotNull();

                // the expiry as a wall-clock instant on the JVM clock (same host, same clock, a few ms apart)
                long[] clocks = jdbc.sql("""
                                UPDATE offer SET expires_at = clock_timestamp() + interval '250 milliseconds'
                                 WHERE id = :id
                                RETURNING (extract(epoch FROM expires_at) * 1000)::bigint,
                                          (extract(epoch FROM clock_timestamp()) * 1000)::bigint
                                """)
                        .param("id", offer)
                        .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)})
                        .single();
                jdbc.sql("UPDATE dispatch_job SET run_at = (SELECT expires_at FROM offer WHERE id = :o)"
                                + " WHERE order_id = :id")
                        .param("o", offer)
                        .param("id", order)
                        .update();
                long expiresAtJvm = clocks[0] - clocks[1] + System.currentTimeMillis();
                long acceptAt = expiresAtJvm + ThreadLocalRandom.current().nextLong(-25, 6);

                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<Integer> acceptor = pool.submit(() -> {
                    barrier.await();
                    sleepUntil(acceptAt);
                    return accept(near, offer);
                });
                Future<?> worker = pool.submit(() -> {
                    barrier.await();
                    sleepUntil(expiresAtJvm - 30);
                    while (System.currentTimeMillis() < expiresAtJvm + 300) {
                        engine.runOnce();
                        Thread.sleep(1);
                    }
                    return null;
                });
                int status = acceptor.get();
                worker.get();
                drain();

                boolean assigned = count("SELECT count(*) FROM assignment WHERE order_id = ?", order) == 1;
                if (status == 200) {
                    accepted++;
                    assertThat(assigned)
                            .as("iteration %d: accepted means assigned", i)
                            .isTrue();
                    assertThat(count("SELECT count(*) FROM offer WHERE id = ? AND status = 'ACCEPTED'", offer))
                            .isEqualTo(1);
                    assertThat(count("SELECT count(*) FROM orders WHERE id = ? AND rider_id = ?", order, near))
                            .isEqualTo(1);
                    assertThat(counters(near)).as("iteration %d", i).containsExactly(1, 0);
                    assertThat(counters(far)).as("iteration %d", i).containsExactly(0, 0);
                    assertThat(pendingOffer(order))
                            .as("iteration %d: no new offer after an accept", i)
                            .isNull();
                } else {
                    expired++;
                    assertThat(status)
                            .as("iteration %d: a lost accept is 410 expired", i)
                            .isEqualTo(410);
                    assertThat(assigned)
                            .as("iteration %d: expired means not assigned", i)
                            .isFalse();
                    assertThat(count("SELECT count(*) FROM offer WHERE id = ? AND status = 'EXPIRED'", offer))
                            .isEqualTo(1);
                    assertThat(counters(near)).as("iteration %d", i).containsExactly(0, 0);
                    assertThat(count(
                                    "SELECT count(*) FROM offer WHERE order_id = ? AND rider_id = ? AND status = 'PENDING'",
                                    order,
                                    far))
                            .as("iteration %d: a new offer to the other rider", i)
                            .isEqualTo(1);
                    assertThat(counters(far)).as("iteration %d", i).containsExactly(0, 1);
                }
                assertThat(violations()).as("iteration %d", i).isEmpty();
                // reset for the next iteration; the cancel also releases whatever the outcome held
                assertThat(setStatus(adminToken, order, "CANCELLED")).isEqualTo(200);
                assertThat(counters(near)).containsExactly(0, 0);
                assertThat(counters(far)).containsExactly(0, 0);
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.println("accept-vs-expiry: accepted=" + accepted + " expired=" + expired);
        assertThat(accepted + expired).isEqualTo(50);
    }

    // --- 5. accept against an admin cancel ------------------------------------------------------------

    /**
     * 10 iterations per repetition: the rider accepts while the admin cancels. Either the accept won
     * (assigned, then the cancel ended the assignment and freed the load) or the cancel won (the offer
     * was withdrawn and the accept got 409). The counters end at 0 in both.
     */
    @RepeatedTest(10)
    void acceptAgainstAnAdminCancelIsConsistent() throws Exception {
        UUID rider = ridersAt(2, north(100)).get(0);
        int acceptWon = 0;
        int cancelWon = 0;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 10; i++) {
                UUID order = readyOrder(CENTER);
                drain();
                UUID offer = pendingOffer(order);
                assertThat(offer).isNotNull();
                CyclicBarrier barrier = new CyclicBarrier(2);
                long jitter = ThreadLocalRandom.current().nextLong(0, 4);
                boolean acceptFirst = ThreadLocalRandom.current().nextBoolean();
                Future<Integer> acceptor = pool.submit(() -> {
                    barrier.await();
                    if (!acceptFirst) {
                        Thread.sleep(jitter);
                    }
                    return accept(rider, offer);
                });
                Future<Integer> canceller = pool.submit(() -> {
                    barrier.await();
                    if (acceptFirst) {
                        Thread.sleep(jitter);
                    }
                    return setStatus(adminToken, order, "CANCELLED");
                });
                int acceptStatus = acceptor.get();
                int cancelStatus = canceller.get();

                assertThat(cancelStatus)
                        .as("the cancel of a READY order always works")
                        .isEqualTo(200);
                assertThat(count("SELECT count(*) FROM orders WHERE id = ? AND status = 'CANCELLED'", order))
                        .isEqualTo(1);
                assertThat(counters(rider)).as("load returns to 0").containsExactly(0, 0);
                assertThat(count("SELECT count(*) FROM assignment WHERE status = 'ACTIVE'"))
                        .isZero();
                assertThat(count("SELECT count(*) FROM offer WHERE status = 'PENDING'"))
                        .isZero();
                assertThat(count("SELECT count(*) FROM dispatch_job WHERE order_id = ? AND status = 'DONE'", order))
                        .isEqualTo(1);
                assertThat(redis.opsForSet().members("rider:" + rider + ":orders"))
                        .as("Redis set follows the commit")
                        .isEmpty();
                if (acceptStatus == 200) {
                    acceptWon++;
                    assertThat(count(
                                    "SELECT count(*) FROM assignment WHERE order_id = ? AND status = 'CANCELLED'",
                                    order))
                            .isEqualTo(1);
                    assertThat(count("SELECT count(*) FROM offer WHERE id = ? AND status = 'ACCEPTED'", offer))
                            .isEqualTo(1);
                } else {
                    cancelWon++;
                    assertThat(acceptStatus).as("accept after the cancel").isEqualTo(409);
                    assertThat(count("SELECT count(*) FROM assignment WHERE order_id = ?", order))
                            .isZero();
                    assertThat(count("SELECT count(*) FROM offer WHERE id = ? AND status = 'WITHDRAWN'", offer))
                            .isEqualTo(1);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        System.out.println("accept-vs-cancel: acceptWon=" + acceptWon + " cancelWon=" + cancelWon);
        assertThat(violations()).isEmpty();
    }

    // --- helpers ------------------------------------------------------------------------------------

    /** Starts {@code n} tasks behind one barrier and returns their results. */
    private static <T> List<T> runConcurrently(int n, java.util.function.IntFunction<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CyclicBarrier barrier = new CyclicBarrier(n);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return task.apply(index);
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void sleepUntil(long epochMs) throws InterruptedException {
        long wait = epochMs - System.currentTimeMillis();
        if (wait > 5) {
            Thread.sleep(wait - 3);
        }
        while (System.currentTimeMillis() < epochMs) {
            Thread.onSpinWait();
        }
    }
}
