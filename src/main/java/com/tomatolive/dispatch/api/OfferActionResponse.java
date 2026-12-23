package com.tomatolive.dispatch.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** Answer to decline. Accept uses {@link AcceptResponse}, which adds the order. */
@Schema(name = "OfferAction")
record OfferActionResponse(UUID offerId, UUID orderId, UUID riderId, String status) {}
