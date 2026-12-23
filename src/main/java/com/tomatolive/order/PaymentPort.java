package com.tomatolive.order;

import java.math.BigDecimal;
import java.util.UUID;

/** What the payment module may do to an order. */
public interface PaymentPort {

    /**
     * Marks the order paid, under a row lock. The amount must equal the order total or the total
     * in paise (total x 100). Calling it again for a paid order changes nothing and returns
     * {@link MarkPaidResult#ALREADY_PAID}.
     *
     * @param eventId the provider event id, for logging and the {@link OrderPaid} event
     */
    MarkPaidResult markPaid(UUID orderId, BigDecimal amount, String eventId);
}
