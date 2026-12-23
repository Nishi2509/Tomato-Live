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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * REQ-013 / AC-005.7 under concurrent load with batching on (the default). Kept in its own class, named so that
 * it runs after the older load suites: every RestAssured call opens a new socket, and on Windows the TIME_WAIT
 * sockets of several load suites in one JVM can exhaust the ephemeral ports ("Address already in use: connect").
 */
class LoadBatchingQaTests extends BatchingQaBase {

    @Test
    @Tag("slow")
    void noDoubleAssignmentOrCapacityBreachUnderConcurrentLoadWithBatchingOn() throws Exception {
        int riders = 8;
        int orders = 80;
        freshWorld(riders, 1, 1, 2);
        List<Actor> fleet = actors.riders();
        // restaurants within 250 m and customers within 400 m of each other: everything is batchable
        Random rnd = new Random(7);
        List<Actor> restaurants = new ArrayList<>();
        List<Actor> customers = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            restaurants.add(restaurantAt(north(CENTER, rnd.nextInt(250))));
        }
        for (int i = 0; i < 12; i++) {
            customers.add(customerAt(north(DROP, rnd.nextInt(400))));
        }
        for (Actor r : fleet) {
            ping(r, north(CENTER, rnd.nextInt(150)).lat(), CENTER.lng()).then().statusCode(202);
        }

        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger deliveredCount = new AtomicInteger();
        AtomicInteger serverErrors = new AtomicInteger();
        List<String> violations = new CopyOnWriteArrayList<>();
        Map<String, Integer> acceptsPerOrder = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(riders + 2);

        // riders: poll, accept every offer, hold the order for 1.5 to 3 s, then pick up and deliver
        for (Actor rider : fleet) {
            pool.submit(() -> {
                Random r = new Random(rider.id().hashCode());
                List<String> held = new ArrayList<>();
                long nextPing = 0;
                while (!stop.get()) {
                    try {
                        if (System.currentTimeMillis() > nextPing) {
                            ping(rider, north(CENTER, r.nextInt(150)).lat(), CENTER.lng());
                            nextPing = System.currentTimeMillis() + 5000;
                        }
                        Response offers = offersResponse(rider);
                        if (offers.statusCode() >= 500) {
                            serverErrors.incrementAndGet();
                        }
                        if (offers.statusCode() == 200) {
                            List<Map<String, Object>> list = offers.jsonPath().getList("offers");
                            for (Map<String, Object> o : list) {
                                Response a = accept(rider, String.valueOf(o.get("offer_id")));
                                if (a.statusCode() >= 500) {
                                    serverErrors.incrementAndGet();
                                }
                                if (a.statusCode() == 200) {
                                    String order = String.valueOf(o.get("order_id"));
                                    acceptsPerOrder.merge(order, 1, Integer::sum);
                                    held.add(order);
                                }
                            }
                        }
                        if (held.size() > 2) {
                            violations.add("rider " + rider.id() + " holds " + held.size());
                        }
                        if (!held.isEmpty() && r.nextInt(100) < 50) {
                            String order = held.remove(0);
                            Response p = status(rider, order, "PICKED_UP");
                            Response d = status(rider, order, "DELIVERED");
                            if (p.statusCode() >= 500 || d.statusCode() >= 500) {
                                serverErrors.incrementAndGet();
                            }
                            if (d.statusCode() == 200) {
                                deliveredCount.incrementAndGet();
                            }
                        }
                        Thread.sleep(400);
                    } catch (InterruptedException e) {
                        return;
                    } catch (RuntimeException e) {
                        serverErrors.incrementAndGet();
                    }
                }
            });
        }
        // a watcher that reads the admin invariants and the database every second
        pool.submit(() -> {
            while (!stop.get()) {
                try {
                    Map<String, Object> st = dispatchStats();
                    if (((Number) st.get("double_assignments")).intValue() != 0
                            || ((Number) st.get("riders_over_capacity")).intValue() != 0) {
                        violations.add("stats " + st);
                    }
                    List<Integer> perRider = jdbc.sql(
                                    "SELECT count(*) FROM orders WHERE rider_id IS NOT NULL AND status IN ('READY','ACCEPTED','PICKED_UP') GROUP BY rider_id")
                            .query(Integer.class)
                            .list();
                    for (int n : perRider) {
                        if (n > 2) {
                            violations.add("db: a rider has " + n + " active orders");
                        }
                    }
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    // a read during teardown
                }
            }
        });

        // create the orders at about 8 a second from 6 threads
        ExecutorService creators = Executors.newFixedThreadPool(6);
        List<String> orderIds = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger next = new AtomicInteger();
        for (int t = 0; t < 6; t++) {
            creators.submit(() -> {
                int i;
                while ((i = next.getAndIncrement()) < orders) {
                    try {
                        Actor c = customers.get(i % customers.size());
                        Actor rest = restaurants.get(i % restaurants.size());
                        orderIds.add(readyFrom(c, rest));
                        Thread.sleep(550);
                    } catch (InterruptedException e) {
                        return;
                    } catch (RuntimeException | AssertionError e) {
                        serverErrors.incrementAndGet();
                        System.out.println("QA batching load: create failed " + e);
                    }
                }
            });
        }
        creators.shutdown();
        assertThat(creators.awaitTermination(180, TimeUnit.SECONDS)).isTrue();

        // everything gets delivered eventually
        long end = System.nanoTime() + Duration.ofSeconds(240).toNanos();
        while (System.nanoTime() < end && deliveredCount.get() < orderIds.size()) {
            sleep(500);
        }
        stop.set(true);
        pool.shutdown();
        pool.awaitTermination(20, TimeUnit.SECONDS);

        long batchedAccepted = jdbc.sql("SELECT count(*) FROM offer WHERE batched AND status = 'ACCEPTED'")
                .query(Long.class)
                .single();
        long doubleAccepted =
                acceptsPerOrder.values().stream().filter(n -> n > 1).count();
        Map<String, Object> stats = dispatchStats();
        System.out.println("QA batching load: orders=" + orderIds.size() + " delivered=" + deliveredCount.get()
                + " batchedAccepted=" + batchedAccepted + " doubleAccepted=" + doubleAccepted + " violations="
                + violations + " serverErrors=" + serverErrors + " stats=" + stats);
        assertThat(violations).as("invariant violations seen while running").isEmpty();
        assertThat(serverErrors.get()).as("5xx or exceptions").isZero();
        assertThat(doubleAccepted).as("an order accepted by two riders").isZero();
        assertThat(((Number) stats.get("double_assignments")).intValue()).isZero();
        assertThat(((Number) stats.get("riders_over_capacity")).intValue()).isZero();
        assertThat(batchedAccepted).as("the batching path was really exercised").isGreaterThan(0);
        assertThat(deliveredCount.get()).as("all orders delivered").isEqualTo(orderIds.size());
        for (Actor rider : fleet) {
            assertThat(load(rider)).as("rider back at load 0").isZero();
            assertThat(pending(rider)).isZero();
        }
        long multi = jdbc.sql("SELECT count(*) FROM (SELECT order_id FROM assignment WHERE status = 'ACTIVE'"
                        + " GROUP BY order_id HAVING count(*) > 1) x")
                .query(Long.class)
                .single();
        assertThat(multi).isZero();
    }
}
