package com.tomatolive.dispatch.surge;

import com.tomatolive.rider.NearbyRider;
import com.tomatolive.rider.RiderCapacity;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.shared.geo.Geohash;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every few seconds: ratio = demand / max(supply, 1) per cell, classified with hysteresis, written
 * to Redis (ADR-0014). Strictly a reader of Postgres and of the rider presence: it takes no row
 * locks (one grouped SELECT for demand, one plain SELECT for free slots) and writes only the
 * {@code surge:cell:*} keys, so it can not interfere with dispatch. The hysteresis state is per
 * instance; a restart or a second instance only delays a fall, never a rise.
 */
@Component
@ConditionalOnProperty(prefix = "app.surge", name = "enabled", havingValue = "true", matchIfMissing = true)
class SurgeCalculator {

    private static final Logger log = LoggerFactory.getLogger(SurgeCalculator.class);
    private static final int RIDERS_PER_CELL_LIMIT = 1000;

    private final DemandRepository demandRepository;
    private final RiderLocator locator;
    private final RiderCapacity capacity;
    private final SurgeStore store;
    private final Clock clock;
    private final Map<String, SurgeClassifier.State> states = new HashMap<>();
    private final Map<SurgeLevel, AtomicInteger> cellsPerLevel = new EnumMap<>(SurgeLevel.class);

    SurgeCalculator(
            DemandRepository demandRepository,
            RiderLocator locator,
            RiderCapacity capacity,
            SurgeStore store,
            Clock clock,
            MeterRegistry meters) {
        this.demandRepository = demandRepository;
        this.locator = locator;
        this.capacity = capacity;
        this.store = store;
        this.clock = clock;
        for (SurgeLevel level : SurgeLevel.values()) {
            AtomicInteger count = new AtomicInteger();
            cellsPerLevel.put(level, count);
            Gauge.builder("dispatch.surge.cells", count, AtomicInteger::get)
                    .description("Cells currently at each surge level")
                    .tag("level", level.name())
                    .register(meters);
        }
    }

    /** Scheduled entry: a failure is logged and the next run tries again; it never reaches dispatch. */
    @Scheduled(fixedDelayString = "${app.surge.interval-ms:5000}", initialDelayString = "${app.surge.interval-ms:5000}")
    void scheduledRun() {
        try {
            run();
        } catch (RuntimeException e) {
            log.warn("surge calculation failed, will retry: {}", e.toString());
        }
    }

    /** One calculation pass over every cell that has demand or a level still falling. */
    synchronized void run() {
        Map<String, Double> demand = demandRepository.demandByCell();
        Set<String> cells = new HashSet<>(demand.keySet());
        cells.addAll(states.keySet());

        Map<String, Integer> supply = supplyOf(demand.keySet());

        Map<SurgeLevel, Integer> counts = new EnumMap<>(SurgeLevel.class);
        for (String cell : cells) {
            double d = demand.getOrDefault(cell, 0.0);
            int s = supply.getOrDefault(cell, 0);
            double ratio = d / Math.max(s, 1);
            SurgeClassifier.State before = states.getOrDefault(cell, SurgeClassifier.State.INITIAL);
            SurgeClassifier.State after = SurgeClassifier.next(before, ratio);
            if (after.level() != before.level()) {
                log.info(
                        "surge cell {} {} -> {} (demand={} supply={} ratio={})",
                        cell,
                        before.level(),
                        after.level(),
                        d,
                        s,
                        ratio);
            }
            if (after.level() == SurgeLevel.NORMAL && d == 0) {
                states.remove(cell); // nothing left to remember; the key expires by TTL
            } else {
                states.put(cell, after);
            }
            try {
                store.write(
                        new SurgeSnapshot(cell, after.level(), Math.round(ratio * 100) / 100.0, d, s, clock.instant()));
            } catch (RuntimeException e) {
                // one cell's Redis write must not skip the remaining cells; the key just ages out by TTL
                log.warn("surge write failed for cell {}: {}", cell, e.toString());
            }
            counts.merge(after.level(), 1, Integer::sum);
        }
        cellsPerLevel.forEach((level, gauge) -> gauge.set(counts.getOrDefault(level, 0)));
    }

    /** Free slots of the online riders inside each demand cell: one GEO search per cell, one SQL for all. */
    private Map<String, Integer> supplyOf(Set<String> demandCells) {
        Map<UUID, String> riderCell = new HashMap<>();
        for (String cell : demandCells) {
            CellGeometry.Circle circle = CellGeometry.cover(cell);
            for (NearbyRider r : locator.nearbyOnline(circle.center(), circle.radiusM(), RIDERS_PER_CELL_LIMIT)) {
                // the circle also reaches into neighbouring cells; a rider counts only for the cell they stand in
                if (cell.equals(Geohash.cell(r.position()))) {
                    riderCell.put(r.riderId(), cell);
                }
            }
        }
        if (riderCell.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> free = capacity.freeSlots(new ArrayList<>(riderCell.keySet()));
        Map<String, Integer> out = new HashMap<>();
        free.forEach((rider, slots) -> out.merge(riderCell.get(rider), slots, Integer::sum));
        return out;
    }

    /** For tests: the remembered hysteresis state of a cell. */
    synchronized SurgeClassifier.State stateOf(String cell) {
        return states.getOrDefault(cell, SurgeClassifier.State.INITIAL);
    }

    List<String> trackedCells() {
        synchronized (this) {
            return new ArrayList<>(states.keySet());
        }
    }
}
