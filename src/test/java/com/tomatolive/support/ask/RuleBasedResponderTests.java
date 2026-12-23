package com.tomatolive.support.ask;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.support.ask.RuleBasedResponder.Intent;
import com.tomatolive.support.delay.DelayReason;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RuleBasedResponderTests {

    private final RuleBasedResponder rules = new RuleBasedResponder();

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Where is my order?|WHERE",
                "what is the status of my order|WHERE",
                "track my order|WHERE",
                "Why is my order late?|WHY_LATE",
                "why is it taking so long|WHY_LATE",
                "my order is delayed, what happened|WHY_LATE",
                "hello|WHERE"
            })
    void detectsTheIntentFromKeywords(String question, Intent expected) {
        assertThat(rules.detect(question)).isEqualTo(expected);
    }

    @Test
    void whereAnswerCitesStatusRiderDistanceAndEta() {
        OrderFacts f = Fixtures.facts(OrderStatus.PICKED_UP, true, 420, DelayReason.NOT_LATE, null, Map.of(), 1800.0);
        assertThat(rules.answer(f, Intent.WHERE))
                .contains("Your order is PICKED_UP")
                .contains("about 1.8 km from you")
                .contains("about 7 min");
    }

    @Test
    void whyLateAnswerCitesTheReasonFromTheClassifier() {
        OrderFacts f = Fixtures.facts(
                OrderStatus.READY,
                false,
                600,
                DelayReason.OFFER_TIMEOUTS,
                DelayReason.HIGH_DEMAND,
                Map.of("expired_offers", 2),
                null);
        assertThat(rules.answer(f, Intent.WHY_LATE))
                .contains("Your order is READY")
                .contains("running late")
                .contains("did not respond in time")
                .contains("demand is high");
    }

    @Test
    void riderDelayedNamesItsTrigger() {
        OrderFacts f = Fixtures.facts(
                OrderStatus.PICKED_UP,
                true,
                900,
                DelayReason.RIDER_DELAYED,
                null,
                Map.of("trigger", "RIDER_OFFLINE"),
                2500.0);
        assertThat(rules.answer(f, Intent.WHY_LATE)).contains("rider is offline");
    }

    @Test
    void onTimeOrderIsSaidToBeOnTime() {
        assertThat(rules.answer(Fixtures.ready(), Intent.WHY_LATE)).contains("not running late");
    }

    @Test
    void anUnknownEtaIsSaidHonestlyAndAFinishedOrderHasNone() {
        OrderFacts noEta =
                Fixtures.facts(OrderStatus.ACCEPTED, false, null, DelayReason.NOT_LATE, null, Map.of(), null);
        assertThat(rules.answer(noEta, Intent.WHERE)).contains("do not have an estimated arrival");
        OrderFacts delivered =
                Fixtures.facts(OrderStatus.DELIVERED, true, null, DelayReason.NOT_LATE, null, Map.of(), 10.0);
        assertThat(rules.answer(delivered, Intent.WHERE)).contains("DELIVERED").doesNotContain("estimated");
    }
}
