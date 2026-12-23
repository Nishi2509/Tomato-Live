package com.tomatolive.dispatch.application;

import java.util.UUID;

/**
 * A rider who is online, near the pickup, not yet offered this order and had a free slot a moment ago.
 * {@code batched} marks a rider who already holds one compatible order (T-021); the offer is then flagged.
 */
public record Candidate(UUID riderId, double distanceMeters, int freeSlots, boolean batched) {

    public Candidate(UUID riderId, double distanceMeters, int freeSlots) {
        this(riderId, distanceMeters, freeSlots, false);
    }
}
