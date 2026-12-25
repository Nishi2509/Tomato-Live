package com.tomatolive.payment.internal;

import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * The mock payment provider. It builds a payment.succeeded event with a fresh id, signs it with the
 * server secret via the same {@link WebhookSigner}, and sends it through the same verify, parse and
 * process path as the HTTP webhook. The call is in-process (no HTTP hop), which keeps it working
 * behind any proxy while still exercising signature verification. The admin route and the customer
 * Pay now route both call this, so the paid side effects are identical.
 */
@Service
class MockPaymentService {

    private final WebhookVerifier verifier;
    private final EventParser parser;
    private final PaymentEventService service;
    private final JsonMapper mapper;

    MockPaymentService(WebhookVerifier verifier, EventParser parser, PaymentEventService service, JsonMapper mapper) {
        this.verifier = verifier;
        this.parser = parser;
        this.service = service;
        this.mapper = mapper;
    }

    /** Sends a signed payment.succeeded event; throws 422 when the amount does not match the order. */
    Map<String, Object> pay(UUID orderId, BigDecimal amount) {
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
        return out;
    }
}
