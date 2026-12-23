package com.tomatolive.dispatch.batching;

import com.tomatolive.dispatch.surge.SurgeLevel;
import com.tomatolive.shared.geo.GeoPoint;

/**
 * Is a new order on the way of one the rider already holds? Pure geometry, thresholds by surge
 * level (ADR-0014): the new pickup must be within P km of the anchor and the new drop within D km
 * of the held drop. The anchor is the held pickup while that is still ahead (so "near the same
 * restaurant" is the same test), and the rider's current position once the held order is picked up.
 */
public final class BatchingPolicy {

    public boolean compatible(SurgeLevel level, BatchOrder held, BatchOrder candidate, GeoPoint riderPosition) {
        GeoPoint anchor = held.pickedUp() ? riderPosition : held.pickup();
        if (anchor == null) {
            return false; // cannot tell where the rider is, so do not guess
        }
        double pickupKm = candidate.pickup().distanceMetersTo(anchor) / 1000.0;
        double dropKm = candidate.drop().distanceMetersTo(held.drop()) / 1000.0;
        return pickupKm <= level.batchPickupKm() && dropKm <= level.batchDropKm();
    }
}
