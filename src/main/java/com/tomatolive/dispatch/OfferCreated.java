package com.tomatolive.dispatch;

import java.time.Instant;
import java.util.UUID;

/** Published after the commit that created an offer. */
public record OfferCreated(
        UUID offerId, UUID orderId, UUID riderId, int attemptNo, Integer distanceM, Instant expiresAt) {}
