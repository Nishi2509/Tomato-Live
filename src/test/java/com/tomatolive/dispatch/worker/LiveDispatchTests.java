package com.tomatolive.dispatch.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.tomatolive.dispatch.application.DispatchWorkerPool;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** End to end with the worker threads, real time and a 2 s offer timeout. */
class LiveDispatchTests extends LiveDispatchBase {

    private static final Duration PATIENCE = Duration.ofSeconds(20);

    @Autowired
    DispatchWorkerPool pool;

    @Test
    void workersRunAndOfferAfterReadyWithoutBeingCalled() {
        assertThat(pool.isRunning()).isTrue();
        UUID rider = riderAt(north(150), 2);
        UUID order = readyOrder(CENTER);

        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(liveOfferOrders(rider)).containsExactly(order));
        assertThat(offersOf(order)).first().asString().startsWith(rider.toString());
    }

    @Test
    void anUnacceptedOfferExpiresAndTheNextNearestRiderGetsIt() {
        List<UUID> riders = ridersAt(2, north(100), north(600));
        UUID first = riders.get(0);
        UUID second = riders.get(1);
        UUID order = readyOrder(CENTER);

        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(liveOfferOrders(second)).containsExactly(order));

        // only facts that stay true on a slow machine: the second offer may itself expire by now
        assertThat(offersOf(order)).hasSizeGreaterThanOrEqualTo(2);
        assertThat(offersOf(order).get(0)).isEqualTo(first + ":EXPIRED");
        assertThat(offersOf(order).get(1)).startsWith(second.toString());
        assertThat(liveOfferOrders(first)).as("first rider's list is empty").isEmpty();
        assertThat(counters(first)).containsExactly(0, 0);
    }

    @Test
    void noRidersThenARiderAppearsAndGetsTheOffer() {
        UUID order = readyOrder(CENTER);
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(jobResult(order)).endsWith("NO_CANDIDATES"));

        UUID rider = riderAt(north(200), 2);

        // backoff is 1, 2, 4 ... s: the order is retried without any new READY event
        await().atMost(PATIENCE)
                .untilAsserted(() -> assertThat(liveOfferOrders(rider)).containsExactly(order));
        assertThat(jdbc.sql("SELECT status FROM orders WHERE id = :id")
                        .param("id", order)
                        .query(String.class)
                        .single())
                .isEqualTo("READY");
    }
}
