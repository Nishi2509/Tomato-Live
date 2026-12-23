package com.tomatolive.support.delay;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.support.delay.DelayFacts.Job;
import com.tomatolive.support.delay.DelayFacts.Offers;
import com.tomatolive.support.delay.DelayFacts.Rider;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Property-style check with a fixed seed: whatever the facts are, the verdict never names a reason
 * that contradicts the order's actual status or payment state.
 */
class DelayClassifierPropertyTests {

    static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    static final String[] PAYMENT = {"UNPAID", "PAID", "REFUNDED"};
    static final String[] SURGE = {null, "NORMAL", "SURGE"};
    static final String[] LAST_RESULT = {null, "OFFERED", "NO_CANDIDATES", "EXPIRED"};

    final DelayClassifier classifier = new DelayClassifier();

    @Test
    void neverContradictsTheOrderStatus() {
        Random random = new Random(20261222L);
        for (int i = 0; i < 20_000; i++) {
            DelayFacts f = randomFacts(random);
            DelayVerdict v = classifier.classify(f);

            assertThat(v.primary()).as("facts %s", f).isIn(allowedPrimary(f));
            if (v.secondary() != null) {
                assertThat(v.secondary()).isEqualTo(DelayReason.HIGH_DEMAND);
                assertThat(v.primary()).isNotIn(DelayReason.NOT_LATE, DelayReason.HIGH_DEMAND);
            }
            if (v.primary() == DelayReason.NOT_LATE) {
                assertThat(v.secondary()).isNull();
            }
            assertThat(v.evidence()).containsKeys("status", "now", "late");
            assertThat(classifier.classify(f)).isEqualTo(v);
        }
    }

    private static Set<DelayReason> allowedPrimary(DelayFacts f) {
        Set<DelayReason> ok = EnumSet.of(DelayReason.NOT_LATE, DelayReason.UNKNOWN, DelayReason.HIGH_DEMAND);
        if (f.status().isTerminal()) {
            return EnumSet.of(DelayReason.NOT_LATE);
        }
        switch (f.status()) {
            case PLACED -> {
                if ("UNPAID".equals(f.paymentStatus())) {
                    ok.add(DelayReason.PAYMENT_PENDING);
                }
                if ("PAID".equals(f.paymentStatus())) {
                    ok.add(DelayReason.RESTAURANT_ACCEPT_DELAY);
                }
            }
            case ACCEPTED -> ok.add(DelayReason.RESTAURANT_PREP);
            case READY, PICKED_UP -> {
                if (f.assigned()) {
                    ok.add(DelayReason.RIDER_DELAYED);
                } else {
                    ok.add(DelayReason.OFFER_TIMEOUTS);
                    ok.add(DelayReason.NO_RIDER_AVAILABLE);
                }
            }
            default -> {}
        }
        return ok;
    }

    private static DelayFacts randomFacts(Random r) {
        OrderStatus status = OrderStatus.values()[r.nextInt(OrderStatus.values().length)];
        String payment = PAYMENT[r.nextInt(PAYMENT.length)];
        UUID rider = r.nextBoolean() ? UUID.randomUUID() : null;
        Instant placed = ago(r, 120);
        int total = r.nextInt(6);
        Offers offers =
                new Offers(total, r.nextInt(total + 1), r.nextBoolean() ? ago(r, 60) : null, SURGE[r.nextInt(3)]);
        Job job = r.nextBoolean() ? null : new Job("PENDING", LAST_RESULT[r.nextInt(4)], r.nextInt(5));
        Rider riderFacts = rider == null || r.nextInt(5) == 0
                ? null
                : new Rider(
                        rider,
                        r.nextBoolean(),
                        r.nextBoolean() ? ago(r, 10) : null,
                        r.nextInt(8),
                        r.nextInt(200),
                        r.nextInt(1000));
        return new DelayFacts(
                UUID.randomUUID(),
                NOW,
                status,
                payment,
                5 + r.nextInt(40),
                placed,
                r.nextBoolean() ? ago(r, 60) : null,
                r.nextBoolean() ? ago(r, 60) : null,
                r.nextBoolean() ? ago(r, 60) : null,
                r.nextBoolean() ? ago(r, 60) : null,
                r.nextBoolean() ? NOW.plus(Duration.ofMinutes(r.nextInt(120) - 60)) : null,
                rider,
                r.nextBoolean() ? r.nextInt(3600) : null,
                r.nextBoolean() ? r.nextInt(900) : null,
                offers,
                job,
                riderFacts);
    }

    private static Instant ago(Random r, int maxMinutes) {
        return NOW.minusSeconds(r.nextInt(maxMinutes * 60));
    }
}
