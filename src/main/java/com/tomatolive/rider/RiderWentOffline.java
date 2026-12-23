package com.tomatolive.rider;

import java.time.Instant;
import java.util.UUID;

/** Published by the offline sweeper when a silent rider is removed from the geo index. */
public record RiderWentOffline(UUID riderId, Instant lastSeen) {}
