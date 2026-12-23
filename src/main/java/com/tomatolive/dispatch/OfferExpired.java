package com.tomatolive.dispatch;

import java.time.Instant;
import java.util.UUID;

/** Published after the commit that marked a PENDING offer EXPIRED and released its reservation. */
public record OfferExpired(UUID offerId, UUID orderId, UUID riderId, Instant at) {}
