package com.tomatolive.dispatch.application;

import com.tomatolive.dispatch.OfferExpired;
import com.tomatolive.dispatch.RiderAssigned;
import com.tomatolive.dispatch.infrastructure.AssignmentRepository;
import com.tomatolive.dispatch.infrastructure.JobRepository;
import com.tomatolive.dispatch.infrastructure.OfferRepository;
import com.tomatolive.dispatch.infrastructure.OfferRepository.OfferRef;
import com.tomatolive.dispatch.infrastructure.OfferRepository.OfferState;
import com.tomatolive.order.LockedOrder;
import com.tomatolive.order.OrderAssignment;
import com.tomatolive.order.OrderQueries;
import com.tomatolive.order.OrderView;
import com.tomatolive.rider.RiderActiveOrders;
import com.tomatolive.rider.RiderCapacity;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A rider answers an offer (ADR-0008, Architecture section 5.2). Accept and decline are each one
 * short transaction in the lock order order, offer, rider, job, and each touches ONE rider row, so
 * they can not take part in a rider-row lock cycle with the workers.
 *
 * <p>The order row is locked first (FOR UPDATE), so everything that can change the offer of this
 * order (worker expiry, a cancel, another accept) is serialised behind it. The offer is then flipped
 * with a guarded UPDATE whose expiry test uses the database clock. An answer that is "no" is
 * returned as data and the transaction is committed (a late accept must persist the expiry it
 * found); the HTTP error is thrown only after the transaction ended.
 */
@Service
public class AcceptService {

    private static final Logger log = LoggerFactory.getLogger(AcceptService.class);

    /** The successful accept; {@code order} is the committed snapshot with the rider set. */
    public record Accepted(UUID offerId, UUID orderId, UUID riderId, OrderView order) {}

    public record Declined(UUID offerId, UUID orderId, UUID riderId) {}

    /** What the transaction decided; exactly one of the fields is set. */
    private record Result<T>(T value, ApiException failure, Object afterCommitEvent) {
        static <T> Result<T> ok(T value, Object event) {
            return new Result<>(value, null, event);
        }

        static <T> Result<T> fail(ApiException failure, Object event) {
            return new Result<>(null, failure, event);
        }
    }

    private final OfferRepository offers;
    private final JobRepository jobs;
    private final AssignmentRepository assignments;
    private final OrderAssignment orderAssignment;
    private final OrderQueries orderQueries;
    private final RiderCapacity capacity;
    private final RiderActiveOrders activeOrders;
    private final BatchingAdvisor batching;
    private final DispatchMetrics metrics;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final TransactionTemplate tx;

    AcceptService(
            OfferRepository offers,
            JobRepository jobs,
            AssignmentRepository assignments,
            OrderAssignment orderAssignment,
            OrderQueries orderQueries,
            RiderCapacity capacity,
            RiderActiveOrders activeOrders,
            BatchingAdvisor batching,
            DispatchMetrics metrics,
            ApplicationEventPublisher events,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.offers = offers;
        this.jobs = jobs;
        this.assignments = assignments;
        this.orderAssignment = orderAssignment;
        this.orderQueries = orderQueries;
        this.capacity = capacity;
        this.activeOrders = activeOrders;
        this.batching = batching;
        this.metrics = metrics;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * @throws ApiException 404 not this rider's offer, 410 offer-expired, 409 offer-unavailable
     *     (withdrawn, already accepted, declined, or the order is no longer free)
     */
    public Accepted accept(UUID riderId, UUID offerId) {
        Result<Accepted> result = tx.execute(status -> {
            Result<Accepted> r = doAccept(riderId, offerId);
            if (r.value() == null && r.afterCommitEvent() == null) {
                status.setRollbackOnly(); // nothing was decided that must persist
            }
            return r;
        });
        if (result.value() != null) {
            Accepted a = result.value();
            afterAccept(a);
            return a;
        }
        if (result.afterCommitEvent() != null) {
            metrics.offer("expired");
            publish(result.afterCommitEvent());
        }
        throw result.failure();
    }

    /** @throws ApiException 404 not this rider's offer, 410 offer-expired, 409 offer-unavailable */
    public Declined decline(UUID riderId, UUID offerId) {
        Result<Declined> result = tx.execute(status -> {
            Result<Declined> r = doDecline(riderId, offerId);
            if (r.value() == null) {
                status.setRollbackOnly();
            }
            return r;
        });
        if (result.value() == null) {
            throw result.failure();
        }
        metrics.offer("declined");
        return result.value();
    }

    private Result<Accepted> doAccept(UUID riderId, UUID offerId) {
        OfferRef ref =
                offers.find(offerId).filter(o -> o.riderId().equals(riderId)).orElse(null);
        if (ref == null) {
            return Result.fail(notFound(), null);
        }
        UUID orderId = ref.orderId();
        // 1. order
        LockedOrder order = orderAssignment.lock(orderId).orElse(null);
        if (order == null) {
            return Result.fail(notFound(), null);
        }
        // 2. offer: the guarded flip decides, on the database clock
        if (offers.accept(offerId, riderId)) {
            if (!orderAssignment.claim(orderId, riderId)) {
                // a PENDING offer implies a READY order without a rider; the rollback undoes the flip
                log.error("accepted offer {} but order {} could not be claimed", offerId, orderId);
                return Result.fail(unavailable("The order is no longer available."), null);
            }
            // 3. rider (this one only)
            if (!capacity.convert(riderId)) {
                throw new IllegalStateException("rider " + riderId + " had no pending slot for offer " + offerId);
            }
            assignments.insertActive(orderId, riderId, offerId);
            // 4. job
            jobs.markDone(orderId, "ASSIGNED");
            OrderView view = orderQueries.find(orderId).orElseThrow();
            return Result.ok(new Accepted(offerId, orderId, riderId, view), null);
        }
        return diagnose(offerId, riderId, orderId);
    }

    /** The guarded flip matched nothing. We still hold the order lock, so the state read here is stable. */
    private Result<Accepted> diagnose(UUID offerId, UUID riderId, UUID orderId) {
        OfferState state = offers.state(offerId).orElse(null);
        if (state == null) {
            return Result.fail(notFound(), null);
        }
        switch (state.status()) {
            case "PENDING" -> {
                if (!state.expired() || !offers.expire(offerId)) {
                    return Result.fail(unavailable("The offer could not be accepted; retry."), null);
                }
                // late accept before any worker noticed: expire it here, give the slot back, wake the worker
                if (!capacity.releasePending(riderId)) {
                    throw new IllegalStateException("rider " + riderId + " had no pending slot to release");
                }
                jobs.runNow(orderId);
                return Result.fail(expired(), new OfferExpired(offerId, orderId, riderId, clock.instant()));
            }
            case "EXPIRED" -> {
                return Result.fail(expired(), null);
            }
            case "ACCEPTED" -> {
                return Result.fail(unavailable("This offer was already accepted."), null);
            }
            case "WITHDRAWN" -> {
                return Result.fail(unavailable("This offer was withdrawn (the order is no longer available)."), null);
            }
            default -> {
                return Result.fail(unavailable("This offer was declined."), null);
            }
        }
    }

    private Result<Declined> doDecline(UUID riderId, UUID offerId) {
        OfferRef ref =
                offers.find(offerId).filter(o -> o.riderId().equals(riderId)).orElse(null);
        if (ref == null || orderAssignment.lock(ref.orderId()).isEmpty()) {
            return Result.fail(notFound(), null);
        }
        UUID orderId = ref.orderId();
        if (offers.decline(offerId, riderId)) {
            if (!capacity.releasePending(riderId)) {
                throw new IllegalStateException("rider " + riderId + " had no pending slot to release");
            }
            jobs.runNow(orderId);
            return Result.ok(new Declined(offerId, orderId, riderId), null);
        }
        String status = offers.state(offerId).map(OfferState::status).orElse("");
        return Result.fail("EXPIRED".equals(status) ? expired() : unavailable("This offer is no longer open."), null);
    }

    /** After the commit: Redis set, metrics, event. A failure here must not undo or hide the assignment. */
    private void afterAccept(Accepted a) {
        metrics.offer("accepted");
        if (a.order().readyAt() != null && a.order().assignedAt() != null) {
            metrics.timeToAssign(Duration.between(a.order().readyAt(), a.order().assignedAt()));
        }
        try {
            activeOrders.add(a.riderId(), a.orderId());
        } catch (RuntimeException e) {
            log.warn("could not add order {} to the active set of rider {}", a.orderId(), a.riderId(), e);
        }
        // the stop order is written only now, for an ACCEPTED offer, never when an offer is made (never throws)
        batching.routeChanged(a.riderId());
        publish(new RiderAssigned(
                a.orderId(), a.riderId(), a.offerId(), a.order().assignedAt()));
    }

    private void publish(Object event) {
        try {
            events.publishEvent(event);
        } catch (RuntimeException e) {
            log.warn("listener failed for {}", event, e);
        }
    }

    private static ApiException notFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "Offer not found.");
    }

    private static ApiException expired() {
        return new ApiException(ErrorCode.OFFER_EXPIRED, "The offer expired before it was answered.");
    }

    private static ApiException unavailable(String detail) {
        return new ApiException(ErrorCode.OFFER_UNAVAILABLE, detail);
    }
}
