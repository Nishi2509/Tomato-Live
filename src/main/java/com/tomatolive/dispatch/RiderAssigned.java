package com.tomatolive.dispatch;

import java.time.Instant;
import java.util.UUID;

/** Published after the commit of an accepted offer (the order now has its rider). */
public record RiderAssigned(UUID orderId, UUID riderId, UUID offerId, Instant assignedAt) {}
