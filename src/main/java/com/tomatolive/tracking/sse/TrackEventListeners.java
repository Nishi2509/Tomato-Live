package com.tomatolive.tracking.sse;

import com.tomatolive.dispatch.OfferExpired;
import com.tomatolive.dispatch.RiderAssigned;
import com.tomatolive.order.OrderStatusChanged;
import com.tomatolive.rider.RiderActiveOrders;
import com.tomatolive.rider.RiderMoved;
import com.tomatolive.tracking.eta.EtaPoint;
import com.tomatolive.tracking.eta.EtaResult;
import com.tomatolive.tracking.state.EtaService;
import com.tomatolive.tracking.state.TrackState;
import com.tomatolive.tracking.state.TrackStateStore;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Turns domain events into tracking events: refreshes the track cache and publishes to Redis.
 * Nothing here may throw into the publisher (a status commit, a ping), so every handler catches.
 */
@Component
class TrackEventListeners {

    private static final Logger log = LoggerFactory.getLogger(TrackEventListeners.class);

    private final TrackStateStore store;
    private final EtaService etas;
    private final TrackBroadcaster broadcaster;
    private final RiderActiveOrders activeOrders;
    private final Clock clock;
    private final Counter staleRemoved;
    private final Counter droppedEvents;
    private final TrackHub hub;
    /**
     * Per-order lanes: the work of one order always runs on the same single thread, in submission (commit)
     * order, so a {@code status} can never overtake an earlier one or follow {@code end}.
     */
    private final ThreadPoolExecutor[] lanes;

    TrackEventListeners(
            TrackStateStore store,
            EtaService etas,
            TrackBroadcaster broadcaster,
            RiderActiveOrders activeOrders,
            Clock clock,
            TrackHub hub,
            MeterRegistry meters,
            @Value("${app.tracking.lanes:4}") int laneCount,
            @Value("${app.tracking.lane-queue:1000}") int laneQueue) {
        this.lanes = new ThreadPoolExecutor[Math.max(1, laneCount)];
        for (int i = 0; i < lanes.length; i++) {
            String name = "track-events-" + i;
            lanes[i] = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(laneQueue), r -> {
                Thread t = new Thread(r, name);
                t.setDaemon(true);
                return t;
            });
        }
        this.hub = hub;
        this.droppedEvents = Counter.builder("tracking.events.dropped")
                .description("Domain events tracking could not queue (queue full)")
                .register(meters);
        this.store = store;
        this.etas = etas;
        this.broadcaster = broadcaster;
        this.activeOrders = activeOrders;
        this.clock = clock;
        this.staleRemoved = Counter.builder("tracking.active_set.stale_removed")
                .description("Entries removed from rider:{id}:orders because the order is over or not theirs")
                .register(meters);
    }

    @EventListener
    void onStatusChanged(OrderStatusChanged e) {
        afterCommit(e.orderId(), () -> handleStatusChanged(e));
    }

    private void handleStatusChanged(OrderStatusChanged e) {
        try {
            TrackState s = store.refresh(e.orderId()).orElse(null);
            if (s == null) {
                return;
            }
            broadcaster.publish(e.orderId(), "status", new Payloads.Status(e.to().name(), e.at(), s.riderId(), null));
            if (s.terminal()) {
                broadcaster.publish(e.orderId(), "end", new Payloads.End(e.to().name(), e.at()));
            } else {
                publishEta(s);
            }
        } catch (RuntimeException ex) {
            log.warn("tracking could not handle the status change of order {}", e.orderId(), ex);
        }
    }

    @EventListener
    void onRiderAssigned(RiderAssigned e) {
        afterCommit(e.orderId(), () -> handleRiderAssigned(e));
    }

    private void handleRiderAssigned(RiderAssigned e) {
        try {
            TrackState s = store.refresh(e.orderId()).orElse(null);
            if (s == null) {
                return;
            }
            broadcaster.publish(
                    e.orderId(), "status", new Payloads.Status(s.status().name(), e.assignedAt(), e.riderId(), null));
            EtaService.RiderFix fix = etas.fixOf(e.riderId());
            etas.estimate(s, fix).ifPresent(eta -> {
                if (eta.etaSeconds() != null) {
                    store.saveEtaAtAssignment(s.orderId(), eta.etaSeconds());
                }
                publishEta(s, eta);
            });
        } catch (RuntimeException ex) {
            log.warn("tracking could not handle the assignment of order {}", e.orderId(), ex);
        }
    }

    @EventListener
    void onOfferExpired(OfferExpired e) {
        afterCommit(e.orderId(), () -> handleOfferExpired(e));
    }

    private void handleOfferExpired(OfferExpired e) {
        try {
            TrackState s = store.refresh(e.orderId()).orElse(null);
            if (s == null || s.terminal()) {
                return;
            }
            // the expired rider is not the customer's business: only the fact that dispatch is looking again
            broadcaster.publish(
                    e.orderId(), "status", new Payloads.Status(s.status().name(), e.at(), null, "offer_expired"));
        } catch (RuntimeException ex) {
            log.warn("tracking could not handle the offer expiry of order {}", e.orderId(), ex);
        }
    }

    /**
     * Hands the work to the tracking executor once the publisher's transaction has committed. The listener
     * itself must stay trivial: after-commit callbacks run on the request thread while it still holds its
     * database connection, so any database or slow Redis work there can exhaust the pool (it did, under load).
     * A plain {@code @EventListener} with a manual synchronization, like the dispatch module's, also keeps
     * Modulith's publication registry (a second connection per callback) out of the path.
     */
    private void afterCommit(UUID orderId, Runnable work) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(orderId, work);
                }
            });
        } else {
            submit(orderId, work);
        }
    }

    private void submit(UUID orderId, Runnable work) {
        try {
            lanes[Math.floorMod(orderId.hashCode(), lanes.length)].execute(work);
        } catch (RejectedExecutionException e) {
            // never block the committing request; the periodic catch-up repairs the streams, and the cache,
            // which may now be behind, is dropped so the next reader goes to the database
            droppedEvents.increment();
            store.evict(orderId);
            log.warn("tracking event queue is full, event of order {} dropped", orderId);
        }
    }

    @PreDestroy
    void shutdown() {
        for (ThreadPoolExecutor lane : lanes) {
            lane.shutdownNow();
        }
    }

    /** Runs on the ping request thread, so it stays cheap: Redis only, one DB read at most per stale entry. */
    @EventListener
    void onRiderMoved(RiderMoved e) {
        for (UUID orderId : e.activeOrderIds()) {
            try {
                pingOrder(e, orderId);
            } catch (RuntimeException ex) {
                log.warn("tracking could not handle the ping of rider {} for order {}", e.riderId(), orderId, ex);
            }
        }
    }

    private void pingOrder(RiderMoved e, UUID orderId) {
        TrackState s = activeStateOf(e.riderId(), orderId);
        if (s == null) {
            return;
        }
        if (!hub.hasClients(orderId) && !broadcaster.hasSubscribers(orderId)) {
            return; // nobody is watching on any instance: skip the publish, the ETA and their Redis calls
        }
        broadcaster.publish(
                orderId,
                "location",
                new Payloads.Location(e.position().lat(), e.position().lng(), e.heading(), e.speed(), e.ts()));
        // the ping just arrived, so the rider is fresh by definition whatever clock the device sent
        EtaService.RiderFix fix = new EtaService.RiderFix(
                new EtaPoint(e.position().lat(), e.position().lng()), clock.instant());
        etas.estimate(s, fix).ifPresent(eta -> publishEta(s, eta));
    }

    /**
     * The state of an order the rider really is delivering, or null. The Redis set can drift (a cancel's
     * remove can land before the accept's add, or Redis can be down at commit), so an entry is only trusted
     * after a check: a finished order or another rider's order is removed from the set and skipped. A cached
     * non-terminal state that disagrees may just be behind a fresh assignment, so the database decides.
     */
    private TrackState activeStateOf(UUID riderId, UUID orderId) {
        TrackState s = store.get(orderId).orElse(null);
        if (s == null) {
            // not in the database: nothing to track, and not ours to clean up (the set belongs to the rider module)
            return null;
        }
        if (!s.terminal() && !riderId.equals(s.riderId())) {
            s = store.refresh(orderId).orElse(null);
            if (s == null) {
                return null;
            }
        }
        if (s.terminal() || !riderId.equals(s.riderId())) {
            activeOrders.remove(riderId, orderId);
            staleRemoved.increment();
            log.info("removed stale order {} from the active set of rider {}", orderId, riderId);
            return null;
        }
        return s;
    }

    private void publishEta(TrackState s) {
        EtaService.RiderFix fix = s.riderId() == null ? null : etas.fixOf(s.riderId());
        etas.estimate(s, fix).ifPresent(eta -> publishEta(s, eta));
    }

    private void publishEta(TrackState s, EtaResult eta) {
        store.saveEta(s.orderId(), eta);
        broadcaster.publish(s.orderId(), "eta", Payloads.Eta.of(eta));
    }
}
