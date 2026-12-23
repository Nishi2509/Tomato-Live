package com.tomatolive.order;

/** Outcome of {@link PaymentPort#markPaid}. */
public enum MarkPaidResult {
    APPLIED,
    ALREADY_PAID,
    AMOUNT_MISMATCH,
    NOT_FOUND
}
