package com.tomatolive.support.delay;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.support.delay.DelayFacts.Job;
import com.tomatolive.support.delay.DelayFacts.Offers;
import com.tomatolive.support.delay.DelayFacts.Rider;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** One test per reason, with a fixed clock; the evidence must carry the values behind the rule. */
class DelayClassifierTests {

    static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID RIDER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    final DelayClassifier classifier = new DelayClassifier();

    static Instant ago(long minutes) {
        return CLOCK.instant().minus(Duration.ofMinutes(minutes));
    }

    /** A PLACED, unpaid order placed {@code minutes} ago; the other tests tweak it. */
    static Builder placed(long minutes) {
        return new Builder(OrderStatus.PLACED, "UNPAID").placedAt(ago(minutes));
    }

    static final class Builder {
        OrderStatus status;
        String payment;
        int prep = 15;
        Instant placedAt = ago(1);
        Instant paidAt;
        Instant acceptedAt;
        Instant readyAt;
        Instant assignedAt;
        Instant promisedAt;
        UUID riderId;
        Integer eta;
        Integer etaGrowth;
        Offers offers = Offers.none();
        Job job;
        Rider rider;

        Builder(OrderStatus status, String payment) {
            this.status = status;
            this.payment = payment;
        }

        Builder placedAt(Instant v) {
            placedAt = v;
            return this;
        }

        Builder paidAt(Instant v) {
            paidAt = v;
            return this;
        }

        Builder accepted(Instant at, Instant promised) {
            status = OrderStatus.ACCEPTED;
            payment = "PAID";
            acceptedAt = at;
            promisedAt = promised;
            return this;
        }

        Builder ready(Instant at, Instant promised) {
            status = OrderStatus.READY;
            payment = "PAID";
            acceptedAt = at.minus(Duration.ofMinutes(10));
            readyAt = at;
            promisedAt = promised;
            return this;
        }

        Builder offers(int total, int expired, String surge) {
            offers = new Offers(total, expired, total == 0 ? null : ago(1), surge);
            return this;
        }

        Builder job(String lastResult) {
            job = new Job("PENDING", lastResult, 3);
            return this;
        }

        Builder assignedTo(Rider r) {
            riderId = RIDER;
            assignedAt = ago(8);
            rider = r;
            return this;
        }

        Builder eta(Integer seconds) {
            eta = seconds;
            return this;
        }

        DelayFacts build() {
            return new DelayFacts(
                    ORDER,
                    CLOCK.instant(),
                    status,
                    payment,
                    prep,
                    placedAt,
                    paidAt,
                    acceptedAt,
                    readyAt,
                    assignedAt,
                    promisedAt,
                    riderId,
                    eta,
                    etaGrowth,
                    offers,
                    job,
                    rider);
        }
    }

    private DelayVerdict classify(Builder b) {
        return classifier.classify(b.build());
    }

    private static Rider onlineMoving() {
        return new Rider(RIDER, true, ago(0), 6, 150, 900);
    }

    @Test
    void notLateWhenWithinThePromise() {
        DelayVerdict v = classify(new Builder(OrderStatus.ACCEPTED, "PAID").accepted(ago(5), NOW.plusSeconds(600)));

        assertThat(v.primary()).isEqualTo(DelayReason.NOT_LATE);
        assertThat(v.secondary()).isNull();
        assertThat(v.late()).isFalse();
        assertThat(v.evidence())
                .containsEntry("late", false)
                .containsEntry("late_basis", "ON_TIME")
                .containsEntry("promised_at", "2026-12-22T12:10:00Z")
                .containsEntry("status", "ACCEPTED");
    }

    @Test
    void notLateWhenPlacedRecently() {
        DelayVerdict v = classify(placed(9));

        assertThat(v.primary()).isEqualTo(DelayReason.NOT_LATE);
        assertThat(v.evidence()).containsEntry("age_seconds", 540L).containsEntry("threshold_seconds", 600L);
    }

    @Test
    void notLateWhenTheOrderIsFinished() {
        for (OrderStatus done : new OrderStatus[] {OrderStatus.DELIVERED, OrderStatus.CANCELLED}) {
            Builder b = new Builder(done, "PAID").placedAt(ago(90));
            b.promisedAt = ago(60);
            DelayVerdict v = classify(b);

            assertThat(v.primary()).isEqualTo(DelayReason.NOT_LATE);
            assertThat(v.evidence())
                    .containsEntry("late_basis", "ORDER_FINISHED")
                    .containsEntry("status", done.name());
        }
    }

    @Test
    void lateByEtaEvenBeforeThePromiseHasPassed() {
        // promised in 2 min, ETA 8 min: now + 8 min > promised + 5 min
        DelayVerdict v = classify(new Builder(OrderStatus.ACCEPTED, "PAID")
                .accepted(ago(30), NOW.plusSeconds(120))
                .eta(480));

        assertThat(v.late()).isTrue();
        assertThat(v.evidence())
                .containsEntry("late_basis", "ETA_OVER_PROMISE_PLUS_5_MIN")
                .containsEntry("eta_seconds", 480)
                .containsEntry("eta_at", "2026-12-22T12:08:00Z");
    }

    @Test
    void paymentPending() {
        DelayVerdict v = classify(placed(12));

        assertThat(v.primary()).isEqualTo(DelayReason.PAYMENT_PENDING);
        assertThat(v.evidence())
                .containsEntry("payment_status", "UNPAID")
                .containsEntry("placed_at", "2026-12-22T11:48:00Z")
                .containsEntry("age_seconds", 720L)
                .containsEntry("rule_threshold_seconds", 300L);
    }

    @Test
    void restaurantAcceptDelay() {
        DelayVerdict v = classify(
                new Builder(OrderStatus.PLACED, "PAID").placedAt(ago(20)).paidAt(ago(11)));

        assertThat(v.primary()).isEqualTo(DelayReason.RESTAURANT_ACCEPT_DELAY);
        assertThat(v.evidence())
                .containsEntry("paid_at", "2026-12-22T11:49:00Z")
                .containsEntry("unaccepted_seconds", 660L)
                .containsEntry("rule_threshold_seconds", 300L);
    }

    @Test
    void restaurantPrepOverrun() {
        // accepted 30 min ago, prep 15 + 5 grace = deadline 10 min ago; promise passed 3 min ago
        DelayVerdict v = classify(new Builder(OrderStatus.ACCEPTED, "PAID").accepted(ago(30), ago(3)));

        assertThat(v.primary()).isEqualTo(DelayReason.RESTAURANT_PREP);
        assertThat(v.evidence())
                .containsEntry("accepted_at", "2026-12-22T11:30:00Z")
                .containsEntry("prep_minutes", 15)
                .containsEntry("prep_deadline", "2026-12-22T11:50:00Z")
                .containsEntry("overrun_seconds", 600L);
    }

    @Test
    void lateButPrepStillWithinGraceIsUnknown() {
        // accepted 18 min ago (deadline in 2 min) but the promise has passed
        DelayVerdict v = classify(new Builder(OrderStatus.ACCEPTED, "PAID").accepted(ago(18), ago(1)));

        assertThat(v.primary()).isEqualTo(DelayReason.UNKNOWN);
        assertThat(v.evidence()).containsEntry("late_basis", "PAST_PROMISE");
    }

    @Test
    void offerTimeouts() {
        DelayVerdict v = classify(new Builder(OrderStatus.READY, "PAID")
                .ready(ago(6), ago(1))
                .offers(3, 2, "NORMAL")
                .job("OFFERED"));

        assertThat(v.primary()).isEqualTo(DelayReason.OFFER_TIMEOUTS);
        assertThat(v.secondary()).isNull();
        assertThat(v.evidence())
                .containsEntry("expired_offers", 2)
                .containsEntry("total_offers", 3)
                .containsEntry("expired_offers_limit", 2)
                .containsEntry("last_offer_at", "2026-12-22T11:59:00Z");
    }

    @Test
    void oneExpiredOfferIsNotEnough() {
        DelayVerdict v = classify(new Builder(OrderStatus.READY, "PAID")
                .ready(ago(6), ago(1))
                .offers(1, 1, "NORMAL")
                .job("OFFERED"));

        assertThat(v.primary()).isEqualTo(DelayReason.UNKNOWN);
    }

    @Test
    void noRiderAvailableWhenDispatchFindsNobody() {
        DelayVerdict v = classify(
                new Builder(OrderStatus.READY, "PAID").ready(ago(4), ago(1)).job("NO_CANDIDATES"));

        assertThat(v.primary()).isEqualTo(DelayReason.NO_RIDER_AVAILABLE);
        assertThat(v.evidence())
                .containsEntry("ready_at", "2026-12-22T11:56:00Z")
                .containsEntry("waiting_seconds", 240L)
                .containsEntry("total_offers", 0)
                .containsEntry("job_last_result", "NO_CANDIDATES");
    }

    @Test
    void noRiderAvailableWithoutAnyOfferEvenIfNoJobResultYet() {
        DelayVerdict v = classify(new Builder(OrderStatus.READY, "PAID").ready(ago(4), ago(1)));

        assertThat(v.primary()).isEqualTo(DelayReason.NO_RIDER_AVAILABLE);
    }

    @Test
    void noRiderNeedsMoreThanTwoMinutesOfWaiting() {
        DelayVerdict v = classify(
                new Builder(OrderStatus.READY, "PAID").ready(ago(2), ago(1)).job("NO_CANDIDATES"));

        assertThat(v.primary()).isEqualTo(DelayReason.UNKNOWN);
    }

    @Test
    void highDemandIsTheSecondaryReason() {
        DelayVerdict v = classify(new Builder(OrderStatus.READY, "PAID")
                .ready(ago(6), ago(1))
                .offers(2, 2, "SURGE")
                .job("OFFERED"));

        assertThat(v.primary()).isEqualTo(DelayReason.OFFER_TIMEOUTS);
        assertThat(v.secondary()).isEqualTo(DelayReason.HIGH_DEMAND);
        assertThat(v.evidence()).containsEntry("surge_level", "SURGE").containsKey("surge_offer_at");
    }

    @Test
    void highDemandIsPrimaryWhenNothingElseExplainsTheDelay() {
        DelayVerdict v = classify(new Builder(OrderStatus.READY, "PAID")
                .ready(ago(6), ago(1))
                .offers(1, 0, "SURGE")
                .job("OFFERED"));

        assertThat(v.primary()).isEqualTo(DelayReason.HIGH_DEMAND);
        assertThat(v.secondary()).isNull();
    }

    @Test
    void highDemandAloneDoesNotMakeAnOrderLate() {
        DelayVerdict v = classify(new Builder(OrderStatus.READY, "PAID")
                .ready(ago(3), NOW.plusSeconds(600))
                .offers(1, 0, "SURGE"));

        assertThat(v.primary()).isEqualTo(DelayReason.NOT_LATE);
    }

    @Test
    void riderDelayedWhenOffline() {
        DelayVerdict v = classify(new Builder(OrderStatus.READY, "PAID")
                .ready(ago(12), ago(2))
                .assignedTo(new Rider(RIDER, false, ago(4), 0, 0, 0)));

        assertThat(v.primary()).isEqualTo(DelayReason.RIDER_DELAYED);
        assertThat(v.evidence())
                .containsEntry("trigger", "RIDER_OFFLINE")
                .containsEntry("rider_online", false)
                .containsEntry("rider_last_seen", "2026-12-22T11:56:00Z")
                .containsEntry("rider_id", RIDER.toString());
    }

    @Test
    void riderDelayedWhenNotMoving() {
        DelayVerdict v = classify(new Builder(OrderStatus.PICKED_UP, "PAID")
                .ready(ago(20), ago(2))
                .assignedTo(new Rider(RIDER, true, ago(0), 7, 160, 85.4)));

        assertThat(v.primary()).isEqualTo(DelayReason.RIDER_DELAYED);
        assertThat(v.evidence())
                .containsEntry("trigger", "RIDER_STALLED")
                .containsEntry("moved_meters", 85L)
                .containsEntry("sample_count", 7)
                .containsEntry("movement_window_seconds", 180L);
    }

    @Test
    void riderDelayedWhenTheEtaGrew() {
        Builder b = new Builder(OrderStatus.PICKED_UP, "PAID")
                .ready(ago(20), ago(2))
                .assignedTo(onlineMoving());
        b.etaGrowth = 420;

        DelayVerdict v = classify(b);

        assertThat(v.primary()).isEqualTo(DelayReason.RIDER_DELAYED);
        assertThat(v.evidence()).containsEntry("trigger", "ETA_GREW").containsEntry("eta_growth_seconds", 420);
    }

    @Test
    void aMovingRiderWithTooFewSamplesIsNotBlamed() {
        DelayVerdict v = classify(new Builder(OrderStatus.PICKED_UP, "PAID")
                .ready(ago(20), ago(2))
                .assignedTo(new Rider(RIDER, true, ago(0), 1, 0, 0)));

        assertThat(v.primary()).isEqualTo(DelayReason.UNKNOWN);
    }

    @Test
    void unknownWhenLateAndNothingMatches() {
        DelayVerdict v = classify(new Builder(OrderStatus.PICKED_UP, "PAID")
                .ready(ago(20), ago(2))
                .assignedTo(onlineMoving()));

        assertThat(v.primary()).isEqualTo(DelayReason.UNKNOWN);
        assertThat(v.secondary()).isNull();
        assertThat(v.evidence()).containsEntry("late", true).containsEntry("late_basis", "PAST_PROMISE");
    }

    @Test
    void sameFactsGiveTheSameVerdictAndEvidenceOrder() {
        DelayFacts f = new Builder(OrderStatus.READY, "PAID")
                .ready(ago(6), ago(1))
                .offers(2, 2, "SURGE")
                .build();

        DelayVerdict a = classifier.classify(f);
        DelayVerdict b = classifier.classify(f);

        assertThat(a).isEqualTo(b);
        assertThat(a.evidence().keySet()).containsExactlyElementsOf(b.evidence().keySet());
    }
}
