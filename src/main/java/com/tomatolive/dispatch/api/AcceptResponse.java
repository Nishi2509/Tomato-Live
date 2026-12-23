package com.tomatolive.dispatch.api;

import com.tomatolive.dispatch.application.AcceptService.Accepted;
import com.tomatolive.order.OrderView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** 200 of accept: {@code offer_id, order_id, rider_id, status: "ACCEPTED", order}. */
@Schema(name = "AcceptedOffer")
record AcceptResponse(UUID offerId, UUID orderId, UUID riderId, String status, AssignedOrder order) {

    /** The order as it is after the accept: the same key names as {@code GET /api/orders/{id}}, without the items. */
    @Schema(name = "AssignedOrder")
    record AssignedOrder(
            UUID id,
            String status,
            String paymentStatus,
            BigDecimal total,
            String currency,
            UUID customerId,
            UUID restaurantId,
            UUID riderId,
            Rider rider,
            Location pickup,
            Location delivery,
            Instant readyAt,
            Instant assignedAt) {}

    record Rider(UUID id) {}

    record Location(double lat, double lng) {}

    static AcceptResponse of(Accepted a) {
        OrderView o = a.order();
        return new AcceptResponse(
                a.offerId(),
                a.orderId(),
                a.riderId(),
                "ACCEPTED",
                new AssignedOrder(
                        o.id(),
                        o.status().name(),
                        o.paymentStatus(),
                        o.total(),
                        o.currency(),
                        o.customerId(),
                        o.restaurantId(),
                        o.riderId(),
                        o.riderId() == null ? null : new Rider(o.riderId()),
                        new Location(o.pickup().lat(), o.pickup().lng()),
                        new Location(o.drop().lat(), o.drop().lng()),
                        o.readyAt(),
                        o.assignedAt()));
    }
}
