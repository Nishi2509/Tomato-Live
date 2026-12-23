package com.tomatolive.order;

import java.math.BigDecimal;
import java.util.UUID;

/** One priced order line. */
public record OrderItemView(
        UUID id, UUID menuItemId, String name, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {}
