package com.tomatolive.order;

import com.tomatolive.shared.geo.GeoPoint;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Read model of an order for other modules (and the source of the order JSON). */
public record OrderView(
        UUID id,
        UUID customerId,
        UUID restaurantId,
        UUID riderId,
        OrderStatus status,
        String paymentStatus,
        BigDecimal total,
        String currency,
        GeoPoint pickup,
        GeoPoint drop,
        String cell,
        int prepMinutes,
        Instant placedAt,
        Instant paidAt,
        Instant acceptedAt,
        Instant readyAt,
        Instant assignedAt,
        Instant pickedUpAt,
        Instant deliveredAt,
        Instant cancelledAt,
        String cancelReason,
        Instant promisedAt,
        List<OrderItemView> items) {}
