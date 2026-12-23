package com.tomatolive.order.api;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.application.OrderStatusService;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class OrderStatusController {

    private static final int MAX_PREP_MINUTES = 240;
    private static final int MAX_REASON = 500;

    private final OrderStatusService statuses;

    OrderStatusController(OrderStatusService statuses) {
        this.statuses = statuses;
    }

    @Operation(
            summary = "Move an order to the next status",
            description = "Legal moves: PLACED to ACCEPTED (restaurant or admin, only when paid), ACCEPTED to READY,"
                    + " READY to PICKED_UP and PICKED_UP to DELIVERED (assigned rider or admin), and cancellation:"
                    + " PLACED by customer, restaurant or admin; ACCEPTED by restaurant or admin; READY by admin."
                    + " Anything else is 409 illegal-transition. Unpaid acceptance is 409 payment-required.")
    @ApiResponse(responseCode = "200", description = "The updated order")
    @PostMapping("/api/orders/{id}/status")
    OrderResponse change(CurrentActor actor, @PathVariable UUID id, @RequestBody OrderStatusRequest request) {
        OrderStatus to = parse(request.status());
        Integer prep = request.prepMinutes();
        if (prep != null && (prep < 0 || prep > MAX_PREP_MINUTES)) {
            throw invalid("prep_minutes", "must be between 0 and " + MAX_PREP_MINUTES);
        }
        String reason = request.reason() == null ? null : request.reason().strip();
        if (reason != null && reason.length() > MAX_REASON) {
            throw invalid("reason", "must be at most " + MAX_REASON + " characters");
        }
        if (CreateOrderRequest.hasControlCharacters(reason)) {
            throw invalid("reason", CreateOrderRequest.CONTROL_MESSAGE);
        }
        return statuses.change(actor, id, to, reason == null || reason.isEmpty() ? null : reason, prep);
    }

    private static OrderStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalid("status", "is required");
        }
        try {
            return OrderStatus.valueOf(raw.strip().toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException e) {
            throw invalid("status", "must be one of ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED");
        }
    }

    private static ApiException invalid(String field, String message) {
        return new ApiException(
                ErrorCode.VALIDATION_FAILED,
                field + " " + message + ".",
                List.of(Map.of("field", field, "message", message)));
    }
}
