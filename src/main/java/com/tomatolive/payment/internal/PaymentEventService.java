package com.tomatolive.payment.internal;

import com.tomatolive.order.MarkPaidResult;
import com.tomatolive.order.PaymentPort;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Exactly-once processing of a verified event. The claim (INSERT ... ON CONFLICT DO NOTHING) and
 * the order update share one transaction: a concurrent duplicate blocks on the primary-key index
 * until this transaction ends, then sees the conflict and does nothing.
 */
@Service
class PaymentEventService {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventService.class);

    /** What happened to an event. */
    enum Disposition {
        APPLIED,
        ALREADY_PAID,
        AMOUNT_MISMATCH,
        IGNORED,
        DUPLICATE
    }

    private final PaymentEventRepository events;
    private final PaymentPort payments;
    private final EventParser parser;

    PaymentEventService(PaymentEventRepository events, PaymentPort payments, EventParser parser) {
        this.events = events;
        this.payments = payments;
        this.parser = parser;
    }

    /**
     * Unknown order: throws 404 and rolls the claim back, so the id stays free for a retry after the
     * order exists. Every other outcome keeps the id occupied, so a replay is a duplicate.
     */
    @Transactional
    Disposition process(PaymentEvent event) {
        if (!events.claim(event, parser.auditJson(event))) {
            log.info("webhook duplicate event={}", event.id());
            return Disposition.DUPLICATE;
        }
        Disposition outcome;
        if (!event.isSucceeded()) {
            outcome = Disposition.IGNORED;
        } else {
            MarkPaidResult result = payments.markPaid(event.orderId(), event.amount(), event.id());
            outcome = switch (result) {
                case APPLIED -> Disposition.APPLIED;
                case ALREADY_PAID -> Disposition.ALREADY_PAID;
                case AMOUNT_MISMATCH -> Disposition.AMOUNT_MISMATCH;
                case NOT_FOUND -> throw new ApiException(ErrorCode.NOT_FOUND, "Order not found.");
            };
        }
        events.setResult(event.id(), outcome.name());
        log.info("webhook processed event={} type={} result={}", event.id(), event.type(), outcome);
        return outcome;
    }
}
