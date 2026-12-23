package com.tomatolive.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Published in the transaction that flips an order to PAID. */
public record OrderPaid(UUID orderId, BigDecimal amount, String eventId, Instant paidAt) {}
