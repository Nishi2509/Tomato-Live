package com.tomatolive.rider;

import com.tomatolive.shared.geo.GeoPoint;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Published in-memory and synchronously after each applied location ping. Listeners (tracking)
 * must be fast; they run on the ping request thread.
 */
public record RiderMoved(
        UUID riderId, GeoPoint position, Double heading, Double speed, Instant ts, List<UUID> activeOrderIds) {}
