package com.tomatolive.dispatch.application;

import com.tomatolive.dispatch.infrastructure.AssignmentRepository;
import com.tomatolive.dispatch.infrastructure.JobRepository;
import com.tomatolive.dispatch.infrastructure.OfferRepository;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderStatusChanged;
import com.tomatolive.rider.RiderActiveOrders;
import com.tomatolive.rider.RiderCapacity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Side effects of CANCELLED (from READY) and DELIVERED. A plain synchronous listener: it runs inside
 * the status transaction, after the guarded status UPDATE took the order row lock, so it keeps the
 * lock order order, offer, rider, job, and the rider counters can never drift from the order status
 * (they commit or roll back together). Each handler touches at most one rider row, because an order
 * has either an open offer or an active assignment, never both. The Redis active-order set changes
 * only after the commit.
 */
@Component
class CancellationListener {

    private static final Logger log = LoggerFactory.getLogger(CancellationListener.class);

    private final OfferRepository offers;
    private final AssignmentRepository assignments;
    private final JobRepository jobs;
    private final RiderCapacity capacity;
    private final RiderActiveOrders activeOrders;
    private final BatchingAdvisor batching;
    private final DispatchMetrics metrics;

    CancellationListener(
            OfferRepository offers,
            AssignmentRepository assignments,
            JobRepository jobs,
            RiderCapacity capacity,
            RiderActiveOrders activeOrders,
            BatchingAdvisor batching,
            DispatchMetrics metrics) {
        this.offers = offers;
        this.assignments = assignments;
        this.jobs = jobs;
        this.capacity = capacity;
        this.activeOrders = activeOrders;
        this.batching = batching;
        this.metrics = metrics;
    }

    @EventListener
    void onStatusChanged(OrderStatusChanged event) {
        boolean cancelled = event.to() == OrderStatus.CANCELLED && event.from() == OrderStatus.READY;
        boolean delivered = event.to() == OrderStatus.DELIVERED;
        if (!cancelled && !delivered) {
            return;
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(event.to() + " must be published inside the status transaction");
        }
        if (cancelled) {
            cancelled(event.orderId());
        } else {
            delivered(event.orderId());
        }
    }

    /** Offer: withdraw it and give the slot back; assignment: cancel it and give the load back. Job: done. */
    private void cancelled(UUID orderId) {
        List<UUID> withdrawn = offers.withdrawPending(orderId);
        for (UUID riderId : withdrawn) {
            release(capacity.releasePending(riderId), riderId, orderId);
        }
        Optional<UUID> active = assignments.cancel(orderId);
        active.ifPresent(riderId -> release(capacity.releaseActive(riderId), riderId, orderId));
        jobs.markDone(orderId, "CANCELLED");
        afterCommit(() -> {
            withdrawn.forEach(r -> metrics.offer("withdrawn"));
            active.ifPresent(riderId -> removeFromActiveSet(riderId, orderId));
        });
    }

    private void delivered(UUID orderId) {
        Optional<UUID> active = assignments.complete(orderId);
        active.ifPresent(riderId -> release(capacity.releaseActive(riderId), riderId, orderId));
        afterCommit(() -> active.ifPresent(riderId -> removeFromActiveSet(riderId, orderId)));
    }

    /** Clean-up must not veto a cancel or a delivery: a missing counter is logged and counted. */
    private void release(boolean released, UUID riderId, UUID orderId) {
        if (!released) {
            metrics.slotReleaseMismatch();
            log.error("rider {} had no load to release, order={}", riderId, orderId);
        }
    }

    private void removeFromActiveSet(UUID riderId, UUID orderId) {
        try {
            activeOrders.remove(riderId, orderId);
        } catch (RuntimeException e) {
            log.warn("could not remove order {} from the active set of rider {}", orderId, riderId, e);
        }
        batching.routeChanged(riderId); // clears or shortens the stop order; never throws
    }

    private static void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
