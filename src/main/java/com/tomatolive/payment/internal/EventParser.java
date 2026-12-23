package com.tomatolive.payment.internal;

import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import com.tomatolive.shared.web.Problems;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Parses the (already verified) body. Strict on payment.succeeded, lenient on types we ignore. */
@Component
class EventParser {

    /** payment_event.amount is numeric(10,2). */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("99999999.99");

    private static final Pattern PLAIN_TEXT = Pattern.compile("[^\\p{Cntrl}]{1,200}");

    private final JsonMapper mapper;

    EventParser(JsonMapper mapper) {
        this.mapper = mapper;
    }

    PaymentEvent parse(byte[] raw, long signedAt) {
        JsonNode root;
        try {
            root = mapper.readTree(raw);
        } catch (JacksonException e) {
            throw invalid(null, "Body is not valid JSON.");
        }
        if (root == null || !root.isObject()) {
            throw invalid(null, "Body must be a JSON object.");
        }
        String id = text(root.get("id"));
        if (id == null) {
            throw invalid("id", "id is required.");
        }
        String type = text(root.get("type"));
        if (type == null) {
            throw invalid("type", "type is required.");
        }
        JsonNode data = root.get("data");
        boolean succeeded = PaymentEvent.SUCCEEDED.equals(type);
        if (succeeded && (data == null || !data.isObject())) {
            throw invalid("data", "data is required.");
        }
        UUID orderId = data == null ? null : orderId(data.get("order_id"), succeeded);
        BigDecimal amount = data == null ? null : amount(data.get("amount"), succeeded);
        return new PaymentEvent(id, type, orderId, amount, signedAt);
    }

    /** What we store in payment_event.raw: the validated fields only, never the whole payload. */
    String auditJson(PaymentEvent e) {
        Map<String, Object> audit = new java.util.LinkedHashMap<>();
        audit.put("id", e.id());
        audit.put("type", e.type());
        audit.put("order_id", e.orderId() == null ? null : e.orderId().toString());
        audit.put("amount", e.amount());
        return mapper.writeValueAsString(audit);
    }

    private static String text(JsonNode n) {
        if (n == null || !n.isString()) {
            return null;
        }
        String s = n.asString();
        return PLAIN_TEXT.matcher(s).matches() ? s : null;
    }

    private static UUID orderId(JsonNode n, boolean required) {
        if (n == null || !n.isString()) {
            if (required) {
                throw invalid("data.order_id", "data.order_id is required.");
            }
            return null;
        }
        try {
            return UUID.fromString(n.asString());
        } catch (IllegalArgumentException e) {
            if (required) {
                throw invalid("data.order_id", "data.order_id must be a UUID.");
            }
            return null;
        }
    }

    private static BigDecimal amount(JsonNode n, boolean required) {
        BigDecimal value = null;
        if (n != null && n.isNumber()) {
            try {
                value = n.decimalValue();
            } catch (JacksonException e) {
                value = null; // e.g. 1e400 overflows a double to Infinity
            }
        } else if (n != null && n.isString()) {
            try {
                value = new BigDecimal(n.asString().trim());
            } catch (NumberFormatException e) {
                value = null;
            }
        }
        if (value == null || value.signum() < 0 || value.compareTo(MAX_AMOUNT) > 0) {
            if (required) {
                throw invalid("data.amount", "data.amount must be a number between 0 and 99999999.99.");
            }
            return null;
        }
        return value;
    }

    private static ApiException invalid(String field, String message) {
        List<Map<String, Object>> errors =
                field == null ? List.of() : List.of(Problems.fieldError(field, message, null));
        return new ApiException(ErrorCode.VALIDATION_FAILED, message, errors);
    }
}
