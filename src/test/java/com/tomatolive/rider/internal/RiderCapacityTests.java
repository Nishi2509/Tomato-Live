package com.tomatolive.rider.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.rider.RiderCapacity;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

class RiderCapacityTests extends RiderIntegrationBase {

    @Autowired
    RiderCapacity capacity;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    private int[] counters(UUID id) {
        return jdbc.sql("SELECT active_load, pending_offers FROM rider WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new int[] {rs.getInt(1), rs.getInt(2)})
                .single();
    }

    @Test
    void fiftyConcurrentReservationsOnCapacityTwoRiderGiveExactlyTwo() throws Exception {
        UUID rider = newRiders(1, 2).get(0);
        int callers = 50;
        CyclicBarrier barrier = new CyclicBarrier(callers);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return tx.execute(s -> capacity.reserve(rider));
                }));
            }
            int wins = 0;
            for (Future<Boolean> f : futures) {
                if (f.get()) {
                    wins++;
                }
            }
            assertThat(wins).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
        assertThat(counters(rider)).containsExactly(0, 2);
    }

    @Test
    void lifecycleReserveConvertRelease() {
        UUID rider = newRiders(1, 2).get(0);
        assertThat(capacity.reserve(rider)).isTrue();
        assertThat(capacity.reserve(rider)).isTrue();
        assertThat(capacity.reserve(rider)).as("full").isFalse();
        assertThat(capacity.freeSlots(List.of(rider))).isEmpty();

        assertThat(capacity.convert(rider)).isTrue(); // 1 active, 1 pending
        assertThat(counters(rider)).containsExactly(1, 1);
        assertThat(capacity.releasePending(rider)).isTrue(); // 1 active, 0 pending
        assertThat(capacity.freeSlots(List.of(rider))).containsEntry(rider, 1);
        assertThat(capacity.releasePending(rider)).as("nothing pending").isFalse();
        assertThat(capacity.convert(rider)).as("nothing pending").isFalse();
        assertThat(capacity.releaseActive(rider)).isTrue();
        assertThat(capacity.releaseActive(rider)).as("nothing active").isFalse();
        assertThat(counters(rider)).containsExactly(0, 0);
        assertThat(capacity.freeSlots(List.of(rider))).containsEntry(rider, 2);
    }

    @Test
    void unknownRiderIsNeverReserved() {
        assertThat(capacity.reserve(UUID.randomUUID())).isFalse();
        assertThat(capacity.freeSlots(List.of())).isEmpty();
    }

    @Test
    void databaseConstraintIsTheBackstop() {
        UUID rider = newRiders(1, 1).get(0);
        assertThatThrownBy(() -> jdbc.sql("UPDATE rider SET pending_offers = 2 WHERE id = :id")
                        .param("id", rider)
                        .update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
