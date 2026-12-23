package com.tomatolive.order.application;

import com.tomatolive.order.MarkPaidResult;
import com.tomatolive.order.OrderPaid;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.PaymentPort;
import com.tomatolive.order.infrastructure.OrderRepository;
import java.math.BigDecimal;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentPortImpl implements PaymentPort {

    private static final Logger log = LoggerFactory.getLogger(PaymentPortImpl.class);
    private static final BigDecimal PAISE = BigDecimal.valueOf(100);

    private final OrderRepository orders;
    private final ApplicationEventPublisher events;

    PaymentPortImpl(OrderRepository orders, ApplicationEventPublisher events) {
        this.orders = orders;
        this.events = events;
    }

    @Override
    @Transactional
    public MarkPaidResult markPaid(UUID orderId, BigDecimal amount, String eventId) {
        var state = orders.lockPaymentState(orderId);
        if (state.isEmpty()) {
            return MarkPaidResult.NOT_FOUND;
        }
        if ("PAID".equals(state.get().paymentStatus())) {
            return MarkPaidResult.ALREADY_PAID;
        }
        BigDecimal total = state.get().total();
        // Gate 1: providers disagree on units, so both the total and the total in paise are accepted.
        if (amount == null || (amount.compareTo(total) != 0 && amount.compareTo(total.multiply(PAISE)) != 0)) {
            log.info("payment amount mismatch order={} event={}", orderId, eventId);
            return MarkPaidResult.AMOUNT_MISMATCH;
        }
        if (state.get().status() == OrderStatus.CANCELLED) {
            // Money really moved, so the webhook stays 200 and PAID is recorded; ops must refund.
            log.warn("paid-after-cancel, refund needed order={} event={}", orderId, eventId);
            orders.addHistory(
                    orderId,
                    OrderStatus.CANCELLED,
                    OrderStatus.CANCELLED,
                    null,
                    "SYSTEM",
                    "paid-after-cancel, refund needed (event " + eventId + ")");
        }
        var paidAt = orders.markPaid(orderId);
        events.publishEvent(new OrderPaid(orderId, amount, eventId, paidAt));
        return MarkPaidResult.APPLIED;
    }
}
