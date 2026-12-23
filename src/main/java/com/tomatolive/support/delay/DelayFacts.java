package com.tomatolive.support.delay;

import com.tomatolive.order.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Everything the classifier looks at, collected once so that the rules are a pure function of
 * this record. {@code now} is part of the facts, so a result can be reproduced later.
 *
 * @param etaSeconds seconds until delivery from the ETA engine, null when unknown
 * @param etaGrowthSeconds how much the ETA grew since the rider was assigned, null when not tracked
 * @param offers dispatch history of the order (never null; zeros when there were no offers)
 * @param job the dispatch job, null when the order never had one
 * @param rider the assigned rider, null when the order has no rider
 */
public record DelayFacts(
        UUID orderId,
        Instant now,
        OrderStatus status,
        String paymentStatus,
        int prepMinutes,
        Instant placedAt,
        Instant paidAt,
        Instant acceptedAt,
        Instant readyAt,
        Instant assignedAt,
        Instant promisedAt,
        UUID riderId,
        Integer etaSeconds,
        Integer etaGrowthSeconds,
        Offers offers,
        Job job,
        Rider rider) {

    /** @param lastSurgeLevel surge level stored on the latest offer, null without offers */
    public record Offers(int total, int expired, Instant lastOfferAt, String lastSurgeLevel) {
        public static Offers none() {
            return new Offers(0, 0, null, null);
        }
    }

    /** @param lastResult OFFERED, NO_CANDIDATES or EXPIRED; null before the first run */
    public record Job(String status, String lastResult, int attempts) {}

    /**
     * @param lastSeen time of the latest ping, null when the rider never pinged
     * @param sampleCount location samples in the movement window
     * @param sampleSpanSeconds time between the first and the last sample in the window
     * @param movedMeters furthest distance of a sample in the window from the first one
     */
    public record Rider(
            UUID riderId,
            boolean online,
            Instant lastSeen,
            int sampleCount,
            long sampleSpanSeconds,
            double movedMeters) {}

    public boolean assigned() {
        return status == OrderStatus.PICKED_UP || (status == OrderStatus.READY && riderId != null);
    }
}
