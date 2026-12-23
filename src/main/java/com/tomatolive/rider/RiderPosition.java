package com.tomatolive.rider;

import com.tomatolive.shared.geo.GeoPoint;
import java.time.Instant;
import java.util.UUID;

/**
 * Last known position of a rider. {@code lastSeen} is the time of the latest ping (also when the
 * position itself was ignored as out of order); {@code online} is {@code now - lastSeen <
 * RIDER_OFFLINE_AFTER_SECONDS}. {@code heading} and {@code speed} may be null.
 */
public record RiderPosition(
        UUID riderId,
        GeoPoint position,
        Double heading,
        Double speed,
        Instant positionTs,
        Instant lastSeen,
        boolean online) {}
