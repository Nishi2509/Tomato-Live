package com.tomatolive.support.ask;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderView;
import com.tomatolive.support.delay.DelayReason;
import com.tomatolive.support.delay.DelayVerdict;
import java.time.Instant;

/**
 * What the tools know about one order at one moment. It is the single source for the tool
 * results, the structured response fields, the rule-based answer and the grounding validator.
 *
 * @param etaSeconds null when unknown or the order is finished
 * @param distanceToDropM null without a rider position
 */
record OrderFacts(
        OrderView order,
        Instant now,
        Integer etaSeconds,
        DelayVerdict verdict,
        boolean riderAssigned,
        Boolean riderOnline,
        Instant riderLastSeen,
        Double distanceToDropM) {

    OrderStatus status() {
        return order.status();
    }

    Integer etaMinutes() {
        return etaSeconds == null ? null : Math.max(0, (int) Math.round(etaSeconds / 60.0));
    }

    DelayReason primary() {
        return verdict.primary();
    }

    DelayReason secondary() {
        return verdict.secondary();
    }
}
