package com.tomatolive.dispatch.batching;

import com.tomatolive.dispatch.application.BatchingAdvisor;
import com.tomatolive.dispatch.application.Candidate;
import com.tomatolive.dispatch.application.DispatchContext;
import com.tomatolive.dispatch.surge.SurgeLevel;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.rider.RiderPosition;
import com.tomatolive.shared.geo.GeoPoint;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * BATCHING_ENABLED=true. A rider holding exactly one order (accepted, or an open offer) stays a
 * candidate only if the new order is compatible with it; a rider holding two is out (batches are
 * capped at 2 even when the rider's capacity is higher); a rider holding nothing is untouched.
 * It reads only. The capacity guard and its CHECK constraint are unchanged.
 */
@Service
@ConditionalOnProperty(prefix = "app.dispatch", name = "batching-enabled", havingValue = "true", matchIfMissing = true)
class BatchingService implements BatchingAdvisor {

    private static final Logger log = LoggerFactory.getLogger(BatchingService.class);

    static final int MAX_ORDERS_PER_BATCH = 2;

    private final BatchingQueries queries;
    private final RiderLocator locator;
    private final RouteStore routes;
    private final BatchingPolicy policy = new BatchingPolicy();

    BatchingService(BatchingQueries queries, RiderLocator locator, RouteStore routes) {
        this.queries = queries;
        this.locator = locator;
        this.routes = routes;
    }

    @Override
    public List<Candidate> filter(DispatchContext context, List<Candidate> eligible) {
        if (eligible.isEmpty()) {
            return eligible;
        }
        Map<UUID, List<BatchOrder>> held =
                queries.heldBy(eligible.stream().map(Candidate::riderId).toList());
        if (held.isEmpty()) {
            return eligible;
        }
        BatchOrder candidateOrder = queries.order(context.orderId()).orElse(null);
        SurgeLevel level = SurgeLevel.parse(context.surgeLevel());
        List<Candidate> out = new ArrayList<>(eligible.size());
        for (Candidate c : eligible) {
            List<BatchOrder> mine = held.getOrDefault(c.riderId(), List.of());
            if (mine.isEmpty()) {
                out.add(c);
            } else if (candidateOrder != null
                    && mine.size() < MAX_ORDERS_PER_BATCH
                    && policy.compatible(level, mine.get(0), candidateOrder, positionOf(c.riderId()))) {
                out.add(new Candidate(c.riderId(), c.distanceMeters(), c.freeSlots(), true));
            }
        }
        return out;
    }

    @Override
    public List<Candidate> rerank(DispatchContext context, List<Candidate> ranked) {
        if (ranked.stream().noneMatch(Candidate::batched)) {
            return ranked;
        }
        double factor = SurgeLevel.parse(context.surgeLevel()).batchRankFactor();
        return ranked.stream()
                .sorted(Comparator.comparingDouble(
                                (Candidate c) -> c.batched() ? c.distanceMeters() * factor : c.distanceMeters())
                        .thenComparing(Candidate::riderId))
                .toList();
    }

    @Override
    public void routeChanged(UUID riderId) {
        try {
            List<BatchOrder> active = queries.activeOrders(riderId);
            if (active.size() < MAX_ORDERS_PER_BATCH) {
                routes.clear(riderId);
                return;
            }
            routes.write(riderId, RoutePlanner.plan(positionOf(riderId), active));
        } catch (RuntimeException e) {
            // the assignment is committed; a Redis hiccup only costs the multi-stop ETA
            log.warn("could not update the route of rider {}", riderId, e);
        }
    }

    private GeoPoint positionOf(UUID riderId) {
        try {
            Optional<RiderPosition> p = locator.position(riderId);
            return p.map(RiderPosition::position).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
