package com.tomatolive.qa;

import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small evaluator: riders and customers act only through HTTP with eval-hook tokens. The fleet polls
 * its offers, accepts about 90 percent of them after a short random delay, ignores the rest, picks the
 * orders up and delivers them; the admin stats endpoint is read throughout.
 */
class DispatchLoadQaTests extends DispatchRealTtlQaBase {

    @Test
    @Tag("slow")
    void thirtyRidersSixtyOrdersNeverDoubleAssignOrExceedCapacity() throws Exception {
        runLoad(30, 60, 2, 8, 130);
    }

    @Test
    @Tag("slow")
    void hundredRidersThreeHundredOrdersInTwoMinutes() throws Exception {
        runLoad(100, 300, 2, 10, 190);
    }

    private void runLoad(int riders, int orders, int capacity, int placerThreads, int maxSeconds) throws Exception {
        freshWorld(riders, 10, 20, capacity);
        List<Actor> fleet = actors.riders();
        List<Actor> custs = actors.customers();
        List<Actor> rests = actors.restaurants();
        // keep every rider online at a point near the restaurants
        double[] base = {12.9716, 77.5946};
        Random rnd = new Random(42);
        for (Actor r : fleet) {
            ping(r, base[0] + (rnd.nextDouble() - 0.5) * 0.02, base[1] + (rnd.nextDouble() - 0.5) * 0.02)
                    .then()
                    .statusCode(202);
        }
        AtomicInteger serverErrors = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();
        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger late = new AtomicInteger();
        AtomicInteger ignored = new AtomicInteger();
        AtomicInteger delivered = new AtomicInteger();
        AtomicBoolean stop = new AtomicBoolean();
        Map<String, Boolean> seenOffers = new ConcurrentHashMap<>();
        Map<String, Actor> ownerOf = new ConcurrentHashMap<>();
        List<String> violations = Collections.synchronizedList(new ArrayList<>());

        ScheduledExecutorService fleetPool = Executors.newScheduledThreadPool(48);
        // each rider polls every 250 ms
        for (int i = 0; i < fleet.size(); i++) {
            final Actor r = fleet.get(i);
            final Random rr = new Random(1000 + i);
            fleetPool.scheduleWithFixedDelay(
                    () -> {
                        if (stop.get()) {
                            return;
                        }
                        try {
                            Plain res = plainGet(r.token(), "/api/riders/" + r.id() + "/offers");
                            if (res.status() >= 500) {
                                serverErrors.incrementAndGet();
                                return;
                            }
                            List<Map<String, Object>> offers = res.list("offers");
                            for (Map<String, Object> o : offers) {
                                String offerId = String.valueOf(o.get("offer_id"));
                                String orderId = String.valueOf(o.get("order_id"));
                                if (seenOffers.putIfAbsent(offerId, true) != null) {
                                    continue;
                                }
                                if (rr.nextInt(10) == 0) {
                                    ignored.incrementAndGet();
                                    continue;
                                }
                                fleetPool.schedule(
                                        () -> {
                                            try {
                                                Response a = accept(r, offerId);
                                                int code = a.statusCode();
                                                if (code >= 500) {
                                                    serverErrors.incrementAndGet();
                                                } else if (code == 200) {
                                                    accepted.incrementAndGet();
                                                    Response pu = status(r, orderId, "PICKED_UP");
                                                    Response de = status(r, orderId, "DELIVERED");
                                                    if (pu.statusCode() != 200 || de.statusCode() != 200) {
                                                        unexpected.incrementAndGet();
                                                        violations.add(
                                                                "deliver " + pu.statusCode() + "/" + de.statusCode());
                                                    } else {
                                                        delivered.incrementAndGet();
                                                    }
                                                } else if (code == 409 || code == 410) {
                                                    late.incrementAndGet();
                                                } else {
                                                    unexpected.incrementAndGet();
                                                    violations.add("accept " + code);
                                                }
                                            } catch (RuntimeException e) {
                                                unexpected.incrementAndGet();
                                                violations.add(e.toString());
                                            }
                                        },
                                        rr.nextInt(600),
                                        TimeUnit.MILLISECONDS);
                            }
                        } catch (java.util.concurrent.RejectedExecutionException e) {
                            // the run is over
                        } catch (RuntimeException e) {
                            if (!stop.get()) {
                                unexpected.incrementAndGet();
                                violations.add(e.toString());
                            }
                        }
                    },
                    i * 5L,
                    500,
                    TimeUnit.MILLISECONDS);
        }
        // presence keep-alive every 10 s
        fleetPool.scheduleWithFixedDelay(
                () -> {
                    for (Actor r : fleet) {
                        if (stop.get()) {
                            return;
                        }
                        ping(r, base[0] + (rnd.nextDouble() - 0.5) * 0.02, base[1] + (rnd.nextDouble() - 0.5) * 0.02);
                    }
                },
                10,
                10,
                TimeUnit.SECONDS);
        // invariant watcher through the admin endpoint
        ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor();
        watcher.scheduleWithFixedDelay(
                () -> {
                    try {
                        Map<String, Object> s = dispatchStats();
                        if (((Number) s.get("double_assignments")).intValue() != 0
                                || ((Number) s.get("riders_over_capacity")).intValue() != 0) {
                            violations.add("INVARIANT " + s);
                        }
                    } catch (RuntimeException | AssertionError e) {
                        violations.add("stats " + e);
                    }
                },
                0,
                500,
                TimeUnit.MILLISECONDS);

        long start = System.nanoTime();
        ExecutorService placers = Executors.newFixedThreadPool(placerThreads);
        List<Future<String>> placed = new ArrayList<>();
        int perSecond = Math.max(1, orders / 100);
        for (int i = 0; i < orders; i++) {
            final int k = i;
            placed.add(placers.submit(() -> {
                long due = start + (k / perSecond) * 1_000_000_000L; // 60 orders over 60 s, 300 orders over 100 s
                long wait = (due - System.nanoTime()) / 1_000_000;
                if (wait > 0) {
                    Thread.sleep(wait);
                }
                Actor c = custs.get(k % custs.size());
                Actor rest = rests.get(k % rests.size());
                String id = acceptedOrder(c, rest);
                ownerOf.put(id, c);
                Response r = ready(rest, id);
                if (r.statusCode() != 200) {
                    violations.add("ready " + r.statusCode());
                }
                return id;
            }));
        }
        List<String> orderIds = new ArrayList<>();
        for (Future<String> f : placed) {
            orderIds.add(f.get(maxSeconds, TimeUnit.SECONDS));
        }
        placers.shutdown();
        long placedMs = (System.nanoTime() - start) / 1_000_000;

        long deadline = start + Duration.ofSeconds(maxSeconds).toNanos();
        int done = 0;
        while (System.nanoTime() < deadline) {
            done = (int) orderIds.stream()
                    .filter(id -> "DELIVERED"
                            .equals(plainGet(ownerOf.get(id).token(), "/api/orders/" + id)
                                    .path("status")))
                    .count();
            if (done == orders) {
                break;
            }
            sleep(1000);
        }
        long totalMs = (System.nanoTime() - start) / 1_000_000;
        stop.set(true);
        fleetPool.shutdownNow();
        watcher.shutdownNow();

        Map<String, Object> stats = dispatchStats();
        System.out.printf(
                "QA load %d riders %d orders: placed in %d ms, %d delivered after %d ms; accepted=%d late/lost=%d ignored=%d"
                        + " serverErrors=%d unexpected=%d stats=%s%n",
                riders,
                orders,
                placedMs,
                done,
                totalMs,
                accepted.get(),
                late.get(),
                ignored.get(),
                serverErrors.get(),
                unexpected.get(),
                stats);
        assertThat(violations).as("violations seen during the run").isEmpty();
        assertThat(serverErrors.get()).as("5xx responses").isZero();
        assertThat(unexpected.get()).as("unexpected responses").isZero();
        assertThat(((Number) stats.get("double_assignments")).intValue()).isZero();
        assertThat(((Number) stats.get("riders_over_capacity")).intValue()).isZero();
        // every order has at most one rider, and every assignment is a distinct order
        Integer multi = jdbc.sql(
                        "SELECT count(*) FROM (SELECT order_id FROM assignment GROUP BY order_id HAVING count(*) FILTER (WHERE status='ACTIVE') > 1) x")
                .query(Integer.class)
                .single();
        assertThat(multi).isZero();
        assertThat(done).as("orders delivered within %d s", maxSeconds).isEqualTo(orders);
        for (Actor r : fleet) {
            Response v = riderView(r);
            assertThat(((Number) v.path("active_load")).intValue())
                    .as("rider %s load", r.id())
                    .isZero();
            assertThat(((Number) v.path("pending_offers")).intValue()).isLessThanOrEqualTo(capacity);
        }
    }
}
