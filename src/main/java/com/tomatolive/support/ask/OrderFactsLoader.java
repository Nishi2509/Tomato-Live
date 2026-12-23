package com.tomatolive.support.ask;

import com.tomatolive.order.OrderEtaProvider;
import com.tomatolive.order.OrderView;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.rider.RiderPosition;
import com.tomatolive.support.delay.DelayReason;
import com.tomatolive.support.delay.DelayService;
import com.tomatolive.support.delay.DelayVerdict;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Gathers the {@link OrderFacts} of an order through the public APIs of order, rider and the delay classifier. */
@Component
class OrderFactsLoader {

    private final Clock clock;
    private final ObjectProvider<OrderEtaProvider> etaProvider;
    private final RiderLocator riders;
    private final DelayService delays;

    OrderFactsLoader(
            Clock clock, ObjectProvider<OrderEtaProvider> etaProvider, RiderLocator riders, DelayService delays) {
        this.clock = clock;
        this.etaProvider = etaProvider;
        this.riders = riders;
        this.delays = delays;
    }

    OrderFacts load(OrderView order) {
        Instant now = clock.instant();
        OrderEtaProvider provider = etaProvider.getIfAvailable();
        Integer eta = order.status().isTerminal() || provider == null ? null : provider.etaSeconds(order);
        // classify() reads the order again, so a missing row (deleted meanwhile) is treated as not late
        DelayVerdict verdict = delays.classify(order.id())
                .orElseGet(() -> new DelayVerdict(
                        DelayReason.NOT_LATE,
                        null,
                        Map.of("order_id", order.id().toString())));

        boolean assigned = order.riderId() != null;
        Optional<RiderPosition> position = assigned ? riders.position(order.riderId()) : Optional.empty();
        Double distance =
                position.map(p -> p.position().distanceMetersTo(order.drop())).orElse(null);
        return new OrderFacts(
                order,
                now,
                eta,
                verdict,
                assigned,
                assigned ? position.map(RiderPosition::online).orElse(false) : null,
                position.map(RiderPosition::lastSeen).orElse(null),
                distance);
    }
}
