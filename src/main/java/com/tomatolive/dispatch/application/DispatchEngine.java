package com.tomatolive.dispatch.application;

import com.tomatolive.dispatch.OfferCreated;
import com.tomatolive.dispatch.OfferExpired;
import com.tomatolive.dispatch.infrastructure.JobRepository;
import com.tomatolive.dispatch.infrastructure.JobRepository.ClaimedJob;
import com.tomatolive.dispatch.infrastructure.OfferRepository;
import com.tomatolive.dispatch.infrastructure.OfferRepository.CreatedOffer;
import com.tomatolive.dispatch.infrastructure.OfferRepository.PendingOffer;
import com.tomatolive.dispatch.infrastructure.OfferRepository.RiderLastOffer;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.rider.NearbyRider;
import com.tomatolive.rider.RiderCapacity;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.settings.DispatchSettings;
import com.tomatolive.shared.config.AppProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One worker iteration: claim a due job, process it, commit (ADR-0007, Architecture section 6).
 *
 * <p>Lock order (ADR-0008) is order, offer, rider, job. The claim locks the order row (SKIP LOCKED, never waits) and
 * then that order's job row (see {@code JobRepository.claimDue}). After that this class only touches the offer of that
 * order, then rider rows (reserve and release), then updates the job row. Reservation, offer
 * insert and job update commit together, so a crash or an exception leaves no trace and the job is
 * simply due again.
 */
@Service
public class DispatchEngine {

    private static final Logger log = LoggerFactory.getLogger(DispatchEngine.class);

    /** What one iteration did; the events are published only after the commit. */
    private record Outcome(boolean claimed, List<Object> events, Double timeToOfferMs) {
        static final Outcome IDLE = new Outcome(false, List.of(), null);
    }

    private record Reserved(Candidate candidate) {}

    /** The wide search looks at this many times the candidate limit (1000 riders by default). */
    private static final int WIDE_SEARCH_FACTOR = 20;

    private final JobRepository jobs;
    private final OfferRepository offers;
    private final RiderLocator locator;
    private final RiderCapacity capacity;
    private final CandidatePolicy policy;
    private final BatchingAdvisor batching;
    private final AppProperties.Dispatch config;
    private final DispatchSettings settings;
    private final DispatchMetrics metrics;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final TransactionTemplate tx;

    DispatchEngine(
            JobRepository jobs,
            OfferRepository offers,
            RiderLocator locator,
            RiderCapacity capacity,
            CandidatePolicy policy,
            BatchingAdvisor batching,
            AppProperties props,
            DispatchSettings settings,
            DispatchMetrics metrics,
            ApplicationEventPublisher events,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.jobs = jobs;
        this.offers = offers;
        this.locator = locator;
        this.capacity = capacity;
        this.policy = policy;
        this.batching = batching;
        this.config = props.dispatch();
        this.settings = settings;
        this.metrics = metrics;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Claims and processes at most one due job in one short transaction. Never throws: a failing
     * job is logged and rescheduled with backoff, so a poison job can not kill a worker thread.
     *
     * @return true if a job was claimed (the caller should poll again at once), false if idle
     */
    public boolean runOnce() {
        AtomicReference<UUID> claimed = new AtomicReference<>();
        Outcome outcome;
        try {
            outcome = tx.execute(status -> processNext(claimed));
        } catch (RuntimeException e) {
            handleFailure(claimed.get(), e);
            return claimed.get() != null;
        }
        if (outcome == null || !outcome.claimed()) {
            return false;
        }
        publishAfterCommit(outcome);
        return true;
    }

    private Outcome processNext(AtomicReference<UUID> claimed) {
        var maybeJob = jobs.claimDue();
        if (maybeJob.isEmpty()) {
            return Outcome.IDLE;
        }
        ClaimedJob job = maybeJob.get();
        claimed.set(job.orderId());
        List<Object> published = new ArrayList<>();
        Double timeToOfferMs = process(job, published);
        return new Outcome(true, published, timeToOfferMs);
    }

    /** Architecture section 6, steps 1 to 6. Returns READY-to-first-offer ms when a first offer was made. */
    private Double process(ClaimedJob job, List<Object> published) {
        UUID orderId = job.orderId();

        // Step 1: nothing to dispatch any more (assigned, cancelled, delivered): the job is finished.
        if (job.orderStatus() != OrderStatus.READY || job.orderRiderId() != null) {
            closeJob(job);
            return null;
        }

        // Step 2: an existing offer is either still running (spurious wake) or expired.
        PendingOffer pending = offers.findPending(orderId).orElse(null);
        if (pending != null) {
            if (!pending.expired()) {
                jobs.rescheduleAtOfferExpiry(orderId, pending.id());
                return null;
            }
            // Expiry is its own iteration (see expire): this transaction releases ONE rider, then ends.
            expire(orderId, pending, published);
            jobs.runNow(orderId);
            return null;
        }

        // Steps 3 to 5: pick the nearest rider that can take it and offer it to them.
        DispatchContext context = new DispatchContext(orderId, job.pickup(), job.cell(), policy.surgeLevel(job.cell()));
        Reserved reserved = selectAndReserve(context);
        if (reserved == null) {
            // Step 6: nobody. The order stays READY; the job comes back after a backoff.
            jobs.reschedule(orderId, "NO_CANDIDATES");
            return null;
        }
        Candidate rider = reserved.candidate();
        CreatedOffer offer = offers.insert(
                orderId,
                rider.riderId(),
                (int) Math.round(rider.distanceMeters()),
                config.offerTimeoutSeconds(),
                context.surgeLevel(),
                rider.batched());
        jobs.scheduleAtOfferExpiry(orderId, offer.id());
        published.add(new OfferCreated(
                offer.id(),
                orderId,
                rider.riderId(),
                offer.attemptNo(),
                (int) Math.round(rider.distanceMeters()),
                offer.expiresAt()));
        return offer.attemptNo() == 1 ? job.sinceReadyMs() : null;
    }

    /**
     * The offer ran out: PENDING to EXPIRED (guarded) and give the rider's reserved slot back.
     * The caller then ends the transaction. Releasing rider X keeps X's row lock until commit, so
     * reserving rider Y in the same transaction would hold two rider locks, and two workers doing
     * that crosswise deadlock. The re-offer therefore runs in the next iteration (job due now), which
     * holds a single rider lock.
     */
    private void expire(UUID orderId, PendingOffer pending, List<Object> published) {
        if (!offers.expire(pending.id())) {
            throw new IllegalStateException("offer " + pending.id() + " could not be expired");
        }
        if (!capacity.releasePending(pending.riderId())) {
            throw new IllegalStateException("rider " + pending.riderId() + " had no pending slot to release");
        }
        published.add(new OfferExpired(pending.id(), orderId, pending.riderId(), clock.instant()));
    }

    /**
     * The order is not READY-and-unassigned any more. An offer left open here would hold a rider's
     * slot forever, so withdraw it (normally the cancel path already did) before finishing the job.
     */
    private void closeJob(ClaimedJob job) {
        for (UUID riderId : offers.withdrawPending(job.orderId())) {
            // unlike expire() this only warns: a clean-up must never turn into a poison job that retries forever
            if (!capacity.releasePending(riderId)) {
                metrics.slotReleaseMismatch();
                log.warn("rider {} had no pending slot to release, order={}", riderId, job.orderId());
            }
        }
        jobs.markDone(job.orderId(), job.orderRiderId() != null ? "ASSIGNED" : "ORDER_CLOSED");
    }

    /**
     * Nearest-first search over the radius steps. A rider is skipped when offered this order
     * in the last 5 minutes (with the fallback described in the body). The free-slot lookup is only a pre-filter (advisory, it can be stale a moment later);
     * {@code reserve} is the authoritative check, and the first candidate it accepts wins.
     */
    private Reserved selectAndReserve(DispatchContext context) {
        List<RiderLastOffer> history = offers.offerHistory(context.orderId());
        Set<UUID> recent = new HashSet<>();
        history.stream().filter(RiderLastOffer::recent).forEach(h -> recent.add(h.riderId()));
        Reserved found = search(context, recent, Map.of());
        if (found != null || history.isEmpty()) {
            return found;
        }
        // Everybody nearby was offered within 5 minutes. Waiting out the window would stall the order
        // when few riders exist, so ask again, skipping only the rider of the latest offer and preferring
        // the one whose last offer for this order is oldest.
        UUID latest = history.get(history.size() - 1).riderId();
        Map<UUID, Instant> lastOffered = new HashMap<>();
        history.forEach(h -> lastOffered.put(h.riderId(), h.lastAt()));
        return search(context, Set.of(latest), lastOffered);
    }

    /**
     * One pass over the radius steps; {@code lastOffered} (may be empty) orders candidates oldest-offer first.
     *
     * <p>The location store knows nothing about approval or load, so riders who can not take the order may fill the
     * whole candidate limit. A larger radius would then return the same nearest page, so the remaining steps are
     * replaced by one wider search at the largest radius: at most one extra GEO search and one extra free-slot query
     * per pass, which matters when the whole fleet is busy.
     */
    private Reserved search(DispatchContext context, Set<UUID> excluded, Map<UUID, Instant> lastOffered) {
        List<Integer> radii = policy.radiusStepsMeters(context, settings.radiusStepsMeters());
        int limit = config.candidateLimit();
        for (int radius : radii) {
            List<NearbyRider> found = locator.nearbyOnline(context.pickup(), radius, limit);
            Reserved reserved = reserveFirst(context, found, excluded, lastOffered);
            if (reserved != null) {
                return reserved;
            }
            if (found.size() >= limit) {
                List<NearbyRider> wide =
                        locator.nearbyOnline(context.pickup(), radii.get(radii.size() - 1), limit * WIDE_SEARCH_FACTOR);
                return reserveFirst(context, wide, excluded, lastOffered);
            }
        }
        return null;
    }

    private Reserved reserveFirst(
            DispatchContext context, List<NearbyRider> found, Set<UUID> excluded, Map<UUID, Instant> lastOffered) {
        List<NearbyRider> nearby =
                found.stream().filter(n -> !excluded.contains(n.riderId())).toList();
        if (nearby.isEmpty()) {
            return null;
        }
        // only APPROVED riders with a free slot come back (REQ-023); reserve below enforces both again
        Map<UUID, Integer> free =
                capacity.freeSlots(nearby.stream().map(NearbyRider::riderId).toList());
        List<Candidate> eligible = nearby.stream()
                .filter(n -> free.containsKey(n.riderId()))
                .map(n -> new Candidate(n.riderId(), n.distanceMeters(), free.get(n.riderId())))
                .limit(config.candidateLimit()) // nearest first; bounds the batching reads of a wide search
                .toList();
        // batching only filters and flags candidates (reads); the reserve below is still the sole capacity guard
        List<Candidate> ranked = batching.rerank(context, policy.rank(context, batching.filter(context, eligible)));
        if (!lastOffered.isEmpty()) {
            ranked = ranked.stream()
                    .sorted(Comparator.comparing(c -> lastOffered.getOrDefault(c.riderId(), Instant.MIN)))
                    .toList();
        }
        for (Candidate candidate : ranked) {
            if (capacity.reserve(candidate.riderId())) {
                return new Reserved(candidate);
            }
        }
        return null;
    }

    private void publishAfterCommit(Outcome outcome) {
        if (outcome.timeToOfferMs() != null) {
            metrics.timeToOffer(Duration.ofNanos((long) (outcome.timeToOfferMs() * 1_000_000)));
        }
        for (Object event : outcome.events()) {
            if (event instanceof OfferCreated) {
                metrics.offer("created");
            } else if (event instanceof OfferExpired) {
                metrics.offer("expired");
            }
            try {
                events.publishEvent(event);
            } catch (RuntimeException e) {
                // the offer is committed; a failing subscriber must not undo or hide that
                log.warn("listener failed for {}", event, e);
            }
        }
    }

    /**
     * The transaction rolled back, so nothing of this attempt exists (restart safety). Reschedule
     * the job with backoff in a separate short transaction; it only touches the job row.
     */
    private void handleFailure(UUID orderId, RuntimeException e) {
        boolean lostRace = e instanceof DataIntegrityViolationException;
        if (lostRace) {
            metrics.constraintViolation();
            log.warn(
                    "dispatch lost a race on a constraint, order={}: {}",
                    orderId,
                    ((DataIntegrityViolationException) e).getMostSpecificCause().getMessage());
        } else {
            metrics.jobFailure();
            log.error("dispatch job failed, order={}", orderId, e);
        }
        if (orderId == null) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> jobs.reschedule(orderId, lostRace ? "LOST_RACE" : "ERROR"));
        } catch (RuntimeException again) {
            log.error("could not reschedule dispatch job, order={}", orderId, again);
        }
    }
}
