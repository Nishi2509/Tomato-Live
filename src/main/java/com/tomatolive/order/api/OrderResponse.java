package com.tomatolive.order.api;

import com.tomatolive.order.OrderItemView;
import com.tomatolive.order.OrderView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Order JSON (snake_case through the global naming strategy). */
@Schema(name = "Order")
public record OrderResponse(
        UUID id,
        String status,
        BigDecimal total,
        String currency,
        String paymentStatus,
        UUID customerId,
        UUID restaurantId,
        UUID riderId,
        Rider rider,
        Location pickup,
        Location delivery,
        int prepMinutes,
        List<Item> items,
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

        @Schema(description = "Seconds until delivery; null when unknown (always null in the creation snapshot)")
        Integer etaSeconds,

        @Schema(description = "True when a cancelled order was paid: the money must be refunded")
        boolean refundNeeded) {

    public record Rider(UUID id) {}

    public record Location(double lat, double lng) {}

    public record Item(UUID menuItemId, String name, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {}

    public static OrderResponse from(OrderView o, Integer etaSeconds) {
        return new OrderResponse(
                o.id(),
                o.status().name(),
                o.total(),
                o.currency(),
                o.paymentStatus(),
                o.customerId(),
                o.restaurantId(),
                o.riderId(),
                o.riderId() == null ? null : new Rider(o.riderId()),
                new Location(o.pickup().lat(), o.pickup().lng()),
                new Location(o.drop().lat(), o.drop().lng()),
                o.prepMinutes(),
                o.items().stream().map(OrderResponse::item).toList(),
                o.placedAt(),
                o.paidAt(),
                o.acceptedAt(),
                o.readyAt(),
                o.assignedAt(),
                o.pickedUpAt(),
                o.deliveredAt(),
                o.cancelledAt(),
                o.cancelReason(),
                o.promisedAt(),
                etaSeconds,
                o.status() == com.tomatolive.order.OrderStatus.CANCELLED && "PAID".equals(o.paymentStatus()));
    }

    private static Item item(OrderItemView i) {
        return new Item(i.menuItemId(), i.name(), i.quantity(), i.unitPrice(), i.lineTotal());
    }
}
