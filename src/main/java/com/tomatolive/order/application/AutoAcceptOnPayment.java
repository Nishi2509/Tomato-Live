package com.tomatolive.order.application;

import com.tomatolive.order.OrderPaid;
import com.tomatolive.shared.config.AppProperties;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Optional: accept an order as SYSTEM the moment it is paid (AUTO_ACCEPT_ON_PAYMENT). A plain
 * synchronous listener, so the accept happens in the payment transaction.
 */
@Component
class AutoAcceptOnPayment {

    private final OrderStatusService statuses;
    private final boolean enabled;

    AutoAcceptOnPayment(OrderStatusService statuses, AppProperties props) {
        this.statuses = statuses;
        this.enabled = props.webhook().autoAcceptOnPayment();
    }

    @EventListener
    void onPaid(OrderPaid event) {
        if (enabled) {
            statuses.autoAccept(event.orderId());
        }
    }
}
