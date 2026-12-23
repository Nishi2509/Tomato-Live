package com.tomatolive.dispatch.api;

import com.tomatolive.dispatch.infrastructure.OfferRepository.RiderOffer;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** {@code {"offers":[{"offer_id","order_id", ...}]}}: the first two keys are the evaluator contract. */
record OffersResponse(List<Item> offers) {

    record Point(double lat, double lng) {}

    record Item(
            @Schema(description = "Contract key") UUID offerId,
            @Schema(description = "Contract key") UUID orderId,

            @Schema(description = "The offer can no longer be accepted after this instant")
            Instant expiresAt,

            @Schema(description = "Straight-line distance from the rider to the pickup, metres")
            Integer distanceM,

            Point pickup,
            Point drop) {}

    static OffersResponse of(List<RiderOffer> rows) {
        return new OffersResponse(rows.stream()
                .map(o -> new Item(
                        o.offerId(),
                        o.orderId(),
                        o.expiresAt(),
                        o.distanceM(),
                        new Point(o.pickupLat(), o.pickupLng()),
                        new Point(o.dropLat(), o.dropLng())))
                .toList());
    }
}
