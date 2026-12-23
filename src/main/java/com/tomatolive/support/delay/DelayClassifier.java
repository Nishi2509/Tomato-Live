package com.tomatolive.support.delay;

import com.tomatolive.order.OrderStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Deterministic delay-reason rules (Architecture section 9). A pure function of {@link DelayFacts}:
 * no clock, no I/O, same input gives the same output. The first matching rule is the primary
 * reason; a surge on the latest offer is the secondary reason (or the primary one when nothing
 * else explains the delay). Every verdict carries the values that triggered it.
 */
@Component
public class DelayClassifier {

    static final Duration UNACCEPTED_LATE_AFTER = Duration.ofMinutes(10);
    static final Duration ETA_SLACK = Duration.ofMinutes(5);
    static final Duration PAYMENT_GRACE = Duration.ofMinutes(5);
    static final Duration ACCEPT_GRACE = Duration.ofMinutes(5);
    static final Duration PREP_GRACE = Duration.ofMinutes(5);
    static final Duration NO_RIDER_AFTER = Duration.ofMinutes(2);
    static final int EXPIRED_OFFERS_LIMIT = 2;
    static final Duration MOVEMENT_WINDOW = Duration.ofMinutes(3);
    static final Duration MIN_MOVEMENT_SPAN = Duration.ofMinutes(2);
    static final double STALLED_BELOW_METERS = 200;
    static final Duration ETA_GROWTH_LIMIT = Duration.ofMinutes(5);
    static final String SURGE = "SURGE";

    public DelayVerdict classify(DelayFacts f) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("order_id", f.orderId().toString());
        evidence.put("status", f.status().name());
        evidence.put("now", f.now().toString());

        Map<String, Object> late = lateness(f);
        evidence.putAll(late);
        if (!(Boolean) late.get("late")) {
            return new DelayVerdict(DelayReason.NOT_LATE, null, evidence);
        }

        Optional<DelayReason> primary = primaryRule(f, evidence);
        Map<String, Object> surge = surge(f);
        if (primary.isPresent()) {
            if (surge != null) {
                evidence.putAll(surge);
                return new DelayVerdict(primary.get(), DelayReason.HIGH_DEMAND, evidence);
            }
            return new DelayVerdict(primary.get(), null, evidence);
        }
        if (surge != null) {
            evidence.putAll(surge);
            return new DelayVerdict(DelayReason.HIGH_DEMAND, null, evidence);
        }
        return new DelayVerdict(DelayReason.UNKNOWN, null, evidence);
    }

    /** "Late" as defined in Architecture section 9; always includes the key {@code late}. */
    private Map<String, Object> lateness(DelayFacts f) {
        Map<String, Object> e = new LinkedHashMap<>();
        if (f.status().isTerminal()) {
            e.put("late", false);
            e.put("late_basis", "ORDER_FINISHED");
            return e;
        }
        if (f.status() == OrderStatus.PLACED) {
            long age = secondsBetween(f.placedAt(), f.now());
            boolean late = age > UNACCEPTED_LATE_AFTER.toSeconds();
            e.put("late", late);
            e.put("late_basis", "UNACCEPTED_OVER_10_MIN");
            e.put("placed_at", f.placedAt().toString());
            e.put("age_seconds", age);
            e.put("threshold_seconds", UNACCEPTED_LATE_AFTER.toSeconds());
            return e;
        }
        if (f.promisedAt() == null) {
            e.put("late", false);
            e.put("late_basis", "NO_PROMISE_TIME");
            return e;
        }
        boolean pastPromise = f.now().isAfter(f.promisedAt());
        boolean etaOver = f.etaSeconds() != null
                && f.now().plusSeconds(f.etaSeconds()).isAfter(f.promisedAt().plus(ETA_SLACK));
        e.put("late", pastPromise || etaOver);
        e.put("late_basis", pastPromise ? "PAST_PROMISE" : etaOver ? "ETA_OVER_PROMISE_PLUS_5_MIN" : "ON_TIME");
        e.put("promised_at", f.promisedAt().toString());
        if (f.etaSeconds() != null) {
            e.put("eta_seconds", f.etaSeconds());
            e.put("eta_at", f.now().plusSeconds(f.etaSeconds()).toString());
        }
        return e;
    }

    private Optional<DelayReason> primaryRule(DelayFacts f, Map<String, Object> e) {
        return switch (f.status()) {
            case PLACED -> placedRule(f, e);
            case ACCEPTED -> prepRule(f, e);
            case READY, PICKED_UP -> f.assigned() ? riderRule(f, e) : unassignedRule(f, e);
            case DELIVERED, CANCELLED -> Optional.empty();
        };
    }

    private Optional<DelayReason> placedRule(DelayFacts f, Map<String, Object> e) {
        e.put("payment_status", f.paymentStatus());
        if ("UNPAID".equals(f.paymentStatus())) {
            long age = secondsBetween(f.placedAt(), f.now());
            if (age > PAYMENT_GRACE.toSeconds()) {
                e.put("rule_threshold_seconds", PAYMENT_GRACE.toSeconds());
                return Optional.of(DelayReason.PAYMENT_PENDING);
            }
        } else if ("PAID".equals(f.paymentStatus()) && f.paidAt() != null) {
            long wait = secondsBetween(f.paidAt(), f.now());
            if (wait > ACCEPT_GRACE.toSeconds()) {
                e.put("paid_at", f.paidAt().toString());
                e.put("unaccepted_seconds", wait);
                e.put("rule_threshold_seconds", ACCEPT_GRACE.toSeconds());
                return Optional.of(DelayReason.RESTAURANT_ACCEPT_DELAY);
            }
        }
        return Optional.empty();
    }

    private Optional<DelayReason> prepRule(DelayFacts f, Map<String, Object> e) {
        if (f.acceptedAt() == null) {
            return Optional.empty();
        }
        Instant deadline =
                f.acceptedAt().plus(Duration.ofMinutes(f.prepMinutes())).plus(PREP_GRACE);
        if (f.now().isAfter(deadline)) {
            e.put("accepted_at", f.acceptedAt().toString());
            e.put("prep_minutes", f.prepMinutes());
            e.put("prep_deadline", deadline.toString());
            e.put("overrun_seconds", secondsBetween(deadline, f.now()));
            return Optional.of(DelayReason.RESTAURANT_PREP);
        }
        return Optional.empty();
    }

    private Optional<DelayReason> unassignedRule(DelayFacts f, Map<String, Object> e) {
        if (f.status() != OrderStatus.READY) {
            return Optional.empty();
        }
        if (f.offers().expired() >= EXPIRED_OFFERS_LIMIT) {
            e.put("expired_offers", f.offers().expired());
            e.put("total_offers", f.offers().total());
            e.put("expired_offers_limit", EXPIRED_OFFERS_LIMIT);
            if (f.offers().lastOfferAt() != null) {
                e.put("last_offer_at", f.offers().lastOfferAt().toString());
            }
            return Optional.of(DelayReason.OFFER_TIMEOUTS);
        }
        String lastResult = f.job() == null ? null : f.job().lastResult();
        boolean noCandidates = "NO_CANDIDATES".equals(lastResult) || f.offers().total() == 0;
        if (noCandidates && f.readyAt() != null) {
            long waiting = secondsBetween(f.readyAt(), f.now());
            if (waiting > NO_RIDER_AFTER.toSeconds()) {
                e.put("ready_at", f.readyAt().toString());
                e.put("waiting_seconds", waiting);
                e.put("rule_threshold_seconds", NO_RIDER_AFTER.toSeconds());
                e.put("total_offers", f.offers().total());
                e.put("job_last_result", lastResult);
                return Optional.of(DelayReason.NO_RIDER_AVAILABLE);
            }
        }
        return Optional.empty();
    }

    private Optional<DelayReason> riderRule(DelayFacts f, Map<String, Object> e) {
        DelayFacts.Rider r = f.rider();
        boolean offline = r == null || !r.online();
        boolean stalled = r != null
                && r.online()
                && r.sampleCount() >= 2
                && r.sampleSpanSeconds() >= MIN_MOVEMENT_SPAN.toSeconds()
                && r.movedMeters() < STALLED_BELOW_METERS;
        boolean etaGrew = f.etaGrowthSeconds() != null && f.etaGrowthSeconds() > ETA_GROWTH_LIMIT.toSeconds();
        if (!offline && !stalled && !etaGrew) {
            return Optional.empty();
        }
        e.put("rider_id", f.riderId() == null ? null : f.riderId().toString());
        e.put("trigger", offline ? "RIDER_OFFLINE" : stalled ? "RIDER_STALLED" : "ETA_GREW");
        if (f.assignedAt() != null) {
            e.put("assigned_at", f.assignedAt().toString());
        }
        if (r != null) {
            e.put("rider_online", r.online());
            e.put("rider_last_seen", r.lastSeen() == null ? null : r.lastSeen().toString());
            e.put("sample_count", r.sampleCount());
            e.put("moved_meters", Math.round(r.movedMeters()));
            e.put("movement_window_seconds", MOVEMENT_WINDOW.toSeconds());
        } else {
            e.put("rider_online", false);
        }
        if (f.etaGrowthSeconds() != null) {
            e.put("eta_growth_seconds", f.etaGrowthSeconds());
        }
        return Optional.of(DelayReason.RIDER_DELAYED);
    }

    private Map<String, Object> surge(DelayFacts f) {
        if (!SURGE.equals(f.offers().lastSurgeLevel())) {
            return null;
        }
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("surge_level", f.offers().lastSurgeLevel());
        if (f.offers().lastOfferAt() != null) {
            e.put("surge_offer_at", f.offers().lastOfferAt().toString());
        }
        return e;
    }

    private static long secondsBetween(Instant from, Instant to) {
        return Duration.between(from, to).toSeconds();
    }
}
