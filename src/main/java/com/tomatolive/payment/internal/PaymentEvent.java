package com.tomatolive.payment.internal;

import java.math.BigDecimal;
import java.util.UUID;

/** A validated webhook body. {@code orderId} and {@code amount} are non-null for payment.succeeded. */
record PaymentEvent(String id, String type, UUID orderId, BigDecimal amount, long signedAt) {

    static final String SUCCEEDED = "payment.succeeded";

    boolean isSucceeded() {
        return SUCCEEDED.equals(type);
    }
}
