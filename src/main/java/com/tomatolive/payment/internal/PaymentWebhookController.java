package com.tomatolive.payment.internal;

import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PaymentWebhookController {

    private final WebhookVerifier verifier;
    private final EventParser parser;
    private final PaymentEventService service;
    private final int duplicateStatus;

    PaymentWebhookController(
            WebhookVerifier verifier,
            EventParser parser,
            PaymentEventService service,
            com.tomatolive.shared.config.AppProperties props) {
        this.verifier = verifier;
        this.parser = parser;
        this.service = service;
        this.duplicateStatus = props.webhook().duplicateStatus() == 200 ? 200 : 409;
    }

    @Operation(
            summary = "Payment provider webhook",
            description = "Header X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, \"<t>.<raw body>\")>. "
                    + "400 malformed header or body, 401 bad signature or stale timestamp, 404 unknown order, "
                    + "409 duplicate event id (200 if WEBHOOK_DUPLICATE_STATUS=200), 422 amount mismatch.")
    @PostMapping("/api/payments/webhook")
    ResponseEntity<Map<String, Object>> receive(
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody(required = false) byte[] rawBody) {
        byte[] body = rawBody == null ? new byte[0] : rawBody;
        long signedAt = verifier.verify(signature, body);
        return respond(service.process(parser.parse(body, signedAt)));
    }

    private ResponseEntity<Map<String, Object>> respond(PaymentEventService.Disposition outcome) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("received", true);
        switch (outcome) {
            case APPLIED -> out.put("payment_status", "PAID");
            case ALREADY_PAID -> {
                out.put("payment_status", "PAID");
                out.put("already_paid", true);
            }
            case IGNORED -> out.put("ignored", true);
            case DUPLICATE -> {
                if (duplicateStatus != 200) {
                    throw new ApiException(ErrorCode.DUPLICATE_EVENT, "This event id has already been processed.");
                }
                out.put("duplicate", true);
            }
            case AMOUNT_MISMATCH ->
                throw new ApiException(ErrorCode.AMOUNT_MISMATCH, "Payment amount does not match the order total.");
        }
        return ResponseEntity.ok(out);
    }
}
