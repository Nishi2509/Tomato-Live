package com.tomatolive.rider.internal;

import java.time.Instant;
import java.util.UUID;

record RiderResponse(
        UUID id,
        int capacity,
        int activeLoad,
        int pendingOffers,
        boolean online,
        Instant lastSeen,
        Double lat,
        Double lng) {}
