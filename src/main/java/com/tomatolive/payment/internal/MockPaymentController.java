package com.tomatolive.payment.internal;

import com.tomatolive.order.OrderQueries;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * Mock payment provider. It builds a payment.succeeded event with a fresh id, signs it with the
 * server secret via the same {@link WebhookSigner}, and sends it through the same verify, parse and
 * process path as the HTTP webhook. The call is in-process (no HTTP hop), which keeps it working
 * behind any proxy while still exercising signature verification.
 */
@RestController
class MockPaymentController {

    record MockPaymentRequest(BigDecimal amount) {}

    private final OrderQueries orders;
    private final WebhookVerifier verifier;
    private final EventParser parser;
    private final PaymentEventService service;
    private final JsonMapper mapper;

    MockPaymentController(
            OrderQueries orders,
            WebhookVerifier verifier,
            EventParser parser,
            PaymentEventService service,
            JsonMapper mapper) {
        this.orders = orders;
        this.verifier = verifier;
        this.parser = parser;
        this.service = service;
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
        String eventId = "evt_mock_" + UUID.randomUUID();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order_id", orderId.toString());
        data.put("amount", amount);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", eventId);
        event.put("type", PaymentEvent.SUCCEEDED);
        event.put("data", data);
        byte[] body = mapper.writeValueAsString(event).getBytes(StandardCharsets.UTF_8);

        long signedAt = verifier.verify(verifier.sign(body), body);
        var outcome = service.process(parser.parse(body, signedAt));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("event_id", eventId);
        out.put("order_id", orderId);
        out.put("result", outcome.name());
        if (outcome == PaymentEventService.Disposition.AMOUNT_MISMATCH) {
            throw new ApiException(ErrorCode.AMOUNT_MISMATCH, "Payment amount does not match the order total.");
        }
        return ResponseEntity.ok(out);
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
