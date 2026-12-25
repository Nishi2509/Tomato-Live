package com.tomatolive.payment.internal;

import com.tomatolive.order.OrderQueries;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Admin entry to the mock payment provider (see {@link MockPaymentService}). */
@RestController
class MockPaymentController {

    record MockPaymentRequest(BigDecimal amount) {}

    private final OrderQueries orders;
    private final MockPaymentService payments;
    private final JsonMapper mapper;

    MockPaymentController(OrderQueries orders, MockPaymentService payments, JsonMapper mapper) {
        this.orders = orders;
        this.payments = payments;
        this.mapper = mapper;
    }

    @Operation(
            summary = "Mock provider: pay an order (admin)",
            description = "Sends a signed payment.succeeded event for the order. amount defaults to the order total.")
    @PostMapping("/api/admin/mock-payments/{orderId}")
    ResponseEntity<Map<String, Object>> pay(
            CurrentActor actor, @PathVariable UUID orderId, @RequestBody(required = false) byte[] requestBody) {
        if (!actor.isAdmin()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Admin role required.");
        }
        MockPaymentRequest request = parseRequest(requestBody);
        BigDecimal amount = request != null && request.amount() != null
                ? request.amount()
                : orders.find(orderId)
                        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Order not found."))
                        .total();
        return ResponseEntity.ok(payments.pay(orderId, amount));
    }

    /** Parsed by hand so a bodyless POST without a Content-Type works (no 415). */
    private MockPaymentRequest parseRequest(byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        try {
            return mapper.readValue(body, MockPaymentRequest.class);
        } catch (tools.jackson.core.JacksonException e) {
            throw new ApiException(ErrorCode.MALFORMED_REQUEST, "Request body is not valid JSON.");
        }
    }
}
