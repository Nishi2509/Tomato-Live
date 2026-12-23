package com.tomatolive.order.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.swagger.v3.oas.annotations.media.Schema;

/** Lenient status request (ADR-0017): the status is case-insensitive. */
@Schema(name = "OrderStatusRequest")
public record OrderStatusRequest(
        @JsonAlias({
            "to",
            "new_status",
            "newStatus",
            "state",
            "order_status",
            "orderStatus",
            "target_status",
            "targetStatus",
            "new_state",
            "newState"
        })
        @Schema(
                example = "ACCEPTED",
                allowableValues = {"ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED"})
        String status,

        @Schema(description = "Cancellation reason (stored for CANCELLED)")
        String reason,

        @JsonAlias("prepMinutes") @Schema(description = "Only for ACCEPTED; default is the restaurant's")
        Integer prepMinutes) {}
