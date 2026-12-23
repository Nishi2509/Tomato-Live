package com.tomatolive.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Published in the creating transaction when a new order is stored (never on an idempotent replay). */
public record OrderPlaced(UUID orderId, UUID customerId, UUID restaurantId, BigDecimal total, Instant placedAt) {}
