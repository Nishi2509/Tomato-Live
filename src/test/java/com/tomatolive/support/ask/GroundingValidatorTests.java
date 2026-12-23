package com.tomatolive.support.ask;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.support.delay.DelayReason;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GroundingValidatorTests {

    private final GroundingValidator validator = new GroundingValidator();

    private static OrderFacts lateReady(DelayReason primary, DelayReason secondary) {
        return Fixtures.facts(OrderStatus.READY, false, 600, primary, secondary, Map.of(), null);
    }

    private static OrderFacts pickedUp() {
        return Fixtures.facts(OrderStatus.PICKED_UP, true, 480, DelayReason.NOT_LATE, null, Map.of(), 1800.0);
    }

    private GroundingValidator.Result check(String answer, OrderFacts facts) {
        return validator.validate(answer, facts);
    }

    @Test
    void aGroundedAnswerPasses() {
        var r = check(
                "Your order is ready and waiting for a rider. It should arrive in about 10 minutes.", Fixtures.ready());
        assertThat(r.violations()).isEmpty();
    }

    @Test
    void theRuleBasedTemplatePassesItsOwnValidator() {
        var rules = new RuleBasedResponder();
        OrderFacts f = lateReady(DelayReason.NO_RIDER_AVAILABLE, DelayReason.HIGH_DEMAND);
        assertThat(check(rules.answer(f, RuleBasedResponder.Intent.WHY_LATE), f).violations())
                .isEmpty();
        OrderFacts moving = pickedUp();
        assertThat(check(rules.answer(moving, RuleBasedResponder.Intent.WHERE), moving)
                        .violations())
                .isEmpty();
    }

    // status

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Good news, your order has been delivered.",
                "Your order was delivered a few minutes ago.",
                "Your order is DELIVERED.",
                "The rider picked up your order and it is on its way.",
                "Your order has been picked up.",
                "Your order was cancelled.",
                "Your order is out for delivery.",
                "It is not late and it was delivered."
            })
    void aStatusThatContradictsTheOrderIsRejected(String answer) {
        assertThat(check(answer, Fixtures.ready()).grounded()).isFalse();
    }

    @Test
    void theHallucinatedDeliveredIsNamedInTheViolation() {
        assertThat(check("Your order has been delivered.", Fixtures.ready()).violations())
                .contains("status_mismatch:DELIVERED_but_READY");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Your order is ready. It has not been delivered yet.",
                "Your order is ready and will be picked up soon.",
                "Your order is ready to be picked up by a rider.",
                "It is not on its way yet, a rider has not been assigned.",
                "Once it is picked up you will get an update."
            })
    void negatedOrFutureMentionsAreNotClaims(String answer) {
        assertThat(check(answer, Fixtures.ready()).violations()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "After checking I see your order is delivered.",
                "After checking, I see your order is delivered.",
                "No worries your order has been delivered.",
                "No worries, your order has been delivered.",
                "I can see rider details are missing but it was delivered.",
                "If you wonder where it is, your order is delivered."
            })
    void aWordFarBeforeTheMentionDoesNotCancelTheClaim(String answer) {
        assertThat(check(answer, Fixtures.ready()).violations()).contains("status_mismatch:DELIVERED_but_READY");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Your order is ready and not delivered yet.",
                "Your order is not delivered yet.",
                "Your order isn't delivered yet.",
                "Your order has not yet been delivered.",
                "Your order is ready and should be picked up soon."
            })
    void aNegationRightBeforeTheMentionStillCancelsIt(String answer) {
        assertThat(check(answer, Fixtures.ready()).violations()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Rider picked it up already.",
                "The rider has picked it up.",
                "It was dispatched and is out.",
                "The rider left the restaurant with your food.",
                "As expected your order was delivered.",
                "I cannot believe it is delivered.",
                "Yet your order is delivered.",
                "It is not late it was delivered.",
                "Your order is complete.",
                "Your order is at your door.",
                "Your order is at your doorstep."
            })
    void hallucinatedProgressIsRejectedOnAReadyOrder(String answer) {
        assertThat(check(answer, Fixtures.ready()).grounded()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Your order is ready. No rider has been assigned yet.",
                "Your order is ready. No rider assigned yet.",
                "Your order is ready, waiting for a rider to be assigned.",
                "Your order is ready, looking for a rider to be assigned.",
                "Your order is ready. No rider has accepted yet."
            })
    void sayingThatNoRiderIsAssignedIsGrounded(String answer) {
        OrderFacts f = lateReady(DelayReason.NO_RIDER_AVAILABLE, null);
        assertThat(f.riderAssigned()).isFalse();
        assertThat(check(answer, f).violations()).isEmpty();
    }

    @Test
    void anEarlierStatusIsAllowedOnlyInThePastTense() {
        OrderFacts f = pickedUp();
        assertThat(check("Your order was accepted earlier and is now on its way.", f)
                        .grounded())
                .isTrue();
        assertThat(check("Your order is accepted and on its way.", f).grounded())
                .isFalse();
    }

    @Test
    void aCancelledOrderCanBeReportedAsCancelled() {
        OrderFacts f = Fixtures.facts(OrderStatus.CANCELLED, false, null, DelayReason.NOT_LATE, null, Map.of(), null);
        assertThat(check("Your order was cancelled.", f).grounded()).isTrue();
        assertThat(check("Your order was delivered.", f).grounded()).isFalse();
    }

    // ETA

    @Test
    void anEtaWithinTheToleranceIsAccepted() {
        assertThat(check("Your order is ready, arriving in 11 minutes.", Fixtures.ready())
                        .grounded())
                .isTrue();
        assertThat(check("Your order is ready, arriving in 10-12 minutes.", Fixtures.ready())
                        .grounded())
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Your order is ready, arriving in 25 minutes.",
                "Your order is ready, arriving in 5 mins.",
                "Your order is ready, arriving in 1 hour.",
                "Your order is ready, arriving in about an hour.",
                "Your order is ready, arriving in twenty minutes.",
                "Your order is ready, arriving in 10 to 30 minutes."
            })
    void aWrongEtaIsRejected(String answer) {
        assertThat(check(answer, Fixtures.ready()).violations()).anyMatch(v -> v.startsWith("duration_not_in_tools"));
    }

    @Test
    void anEtaWhenThereIsNoEtaIsRejected() {
        OrderFacts noEta =
                Fixtures.facts(OrderStatus.ACCEPTED, false, null, DelayReason.NOT_LATE, null, Map.of(), null);
        assertThat(check("Your order is being prepared and arrives in 20 minutes.", noEta)
                        .grounded())
                .isFalse();
        assertThat(check("Your order is being prepared, I do not have an arrival time yet.", noEta)
                        .grounded())
                .isTrue();
    }

    @Test
    void clockTimesAreRejectedBecauseTheToolsOnlyGiveMinutes() {
        assertThat(check("Your order is ready and arrives by 12:30.", Fixtures.ready())
                        .violations())
                .contains("clock_time");
    }

    @Test
    void durationsFromTheTimestampsAndTheEvidenceAreAllowed() {
        OrderFacts f = Fixtures.facts(
                OrderStatus.READY,
                false,
                600,
                DelayReason.NO_RIDER_AVAILABLE,
                null,
                Map.of("ready_for_seconds", 300),
                null);
        // placed 25 min ago (fixture), ready 5 min ago
        assertThat(check(
                                "It was placed 25 minutes ago and has been ready for 5 minutes, still no rider is available.",
                                f)
                        .violations())
                .isEmpty();
        assertThat(check("It was placed 90 minutes ago.", f).grounded()).isFalse();
    }

    // delay reasons

    @Test
    void aWrongDelayReasonIsRejected() {
        OrderFacts f = lateReady(DelayReason.RESTAURANT_PREP, null);
        assertThat(check("Your order is ready but late because no rider is available nearby.", f)
                        .violations())
                .contains("reason_mismatch:NO_RIDER_AVAILABLE");
        assertThat(check("Your order is late because the payment has not been completed.", f)
                        .violations())
                .contains("reason_mismatch:PAYMENT_PENDING");
    }

    @Test
    void theClassifiedReasonAndItsSecondaryAreAccepted() {
        OrderFacts f = lateReady(DelayReason.NO_RIDER_AVAILABLE, DelayReason.HIGH_DEMAND);
        assertThat(check("It is late: no rider is available nearby and demand is high in your area.", f)
                        .violations())
                .isEmpty();
    }

    @Test
    void anInventedCauseIsRejectedWhateverTheClassifierSaid() {
        OrderFacts f = lateReady(DelayReason.UNKNOWN, null);
        assertThat(check("It is late because of heavy traffic.", f).violations())
                .contains("invented_cause");
        assertThat(check("It is late because of the rain.", f).violations()).contains("invented_cause");
    }

    @Test
    void sayingLateWhenTheOrderIsOnTimeIsRejected() {
        assertThat(check("Your order is ready but it is running late.", Fixtures.ready())
                        .violations())
                .contains("says_late_but_on_time");
        assertThat(check("Your order is ready and it is not late.", Fixtures.ready())
                        .grounded())
                .isTrue();
    }

    @Test
    void sayingOnTimeWhenTheOrderIsLateIsRejected() {
        OrderFacts f = lateReady(DelayReason.OFFER_TIMEOUTS, null);
        assertThat(check("Your order is ready and on time.", f).violations()).contains("says_on_time_but_late");
        assertThat(check("Your order is ready and not late.", f).violations()).contains("says_on_time_but_late");
    }

    // rider

    @Test
    void aMadeUpRiderNameIsRejected() {
        assertThat(check("Your order is on its way with rider Ravi.", pickedUp())
                        .violations())
                .contains("rider_name_not_in_tools");
        assertThat(check("Your delivery partner, Arjun, is bringing your order.", pickedUp())
                        .violations())
                .contains("rider_name_not_in_tools");
        assertThat(check("Your order is on its way with a courier named Priya.", pickedUp())
                        .violations())
                .contains("rider_name_not_in_tools");
    }

    @Test
    void aRiderWithoutANameIsFine() {
        assertThat(check("Your rider is on the way and is online.", pickedUp()).violations())
                .isEmpty();
    }

    @Test
    void claimingARiderWhenNoneIsAssignedIsRejected() {
        assertThat(check("Your order is ready and a rider has been assigned.", Fixtures.ready())
                        .violations())
                .contains("rider_not_assigned");
    }

    @Test
    void aDistanceMustMatchTheRiderPosition() {
        OrderFacts f = pickedUp();
        assertThat(check("Your order is on its way, the rider is 1.8 km away.", f)
                        .violations())
                .isEmpty();
        assertThat(check("Your order is on its way, the rider is 5 km away.", f).violations())
                .anyMatch(v -> v.startsWith("distance_not_in_tools"));
        assertThat(check("Your order is ready, the rider is 200 m away.", Fixtures.ready())
                        .violations())
                .anyMatch(v -> v.startsWith("distance_not_in_tools"));
    }

    // shape

    @Test
    void emptyLongAndLinkAnswersAreRejected() {
        assertThat(check("  ", Fixtures.ready()).violations()).containsExactly("empty_answer");
        assertThat(check(null, Fixtures.ready()).violations()).containsExactly("empty_answer");
        assertThat(check("Your order is ready. " + "x".repeat(GroundingValidator.MAX_ANSWER_CHARS), Fixtures.ready())
                        .violations())
                .contains("answer_too_long");
        assertThat(check("Your order is ready, see https://evil.example/track", Fixtures.ready())
                        .violations())
                .contains("contains_link");
    }
}
