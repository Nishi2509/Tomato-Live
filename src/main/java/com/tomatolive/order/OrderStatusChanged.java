package com.tomatolive.order;

import java.time.Instant;
import java.util.UUID;

/** Published in the transaction of every status change; {@code from} is null for the initial PLACED. */
public record OrderStatusChanged(
        UUID orderId, OrderStatus from, OrderStatus to, UUID actorId, String actorRole, Instant at) {}
