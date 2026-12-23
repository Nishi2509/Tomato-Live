package com.tomatolive.support.ask;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.support.delay.DelayReason;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * The deterministic answer: filled-in templates over the same facts the tools return. Used with
 * no LLM configured, and when the LLM fails or its answer is rejected by the grounding validator.
 */
@Component
class RuleBasedResponder {

    enum Intent {
        WHERE,
        WHY_LATE
    }

    private static final Pattern WHY_LATE = Pattern.compile(
            "\\b(?:late|delay|delayed|why|slow|slower|long|longer|taking|stuck|behind|overdue|reason)\\b",
            Pattern.CASE_INSENSITIVE);

    /** "Why" and "late" style questions get the reason too; everything else is a where-is-my-order question. */
    Intent detect(String question) {
        return question != null
                        && WHY_LATE.matcher(question.toLowerCase(Locale.ROOT)).find()
                ? Intent.WHY_LATE
                : Intent.WHERE;
    }

    String answer(OrderFacts f, Intent intent) {
        StringBuilder sb = new StringBuilder(status(f));
        eta(f).ifPresent(e -> sb.append(' ').append(e));
        if (intent == Intent.WHY_LATE) {
            sb.append(' ').append(delay(f));
        }
        return sb.toString();
    }

    private static String status(OrderFacts f) {
        OrderStatus s = f.status();
        String detail = switch (s) {
            case PLACED ->
                "UNPAID".equals(f.order().paymentStatus())
                        ? "it is placed and waiting for payment"
                        : "it is placed and waiting for the restaurant to accept it";
            case ACCEPTED -> "the restaurant accepted it and is preparing it";
            case READY ->
                f.riderAssigned()
                        ? "it is ready and a rider is assigned to pick it up"
                        : "it is ready and waiting for a rider";
            case PICKED_UP -> "it has been picked up and is on its way to you";
            case DELIVERED -> "it has been delivered";
            case CANCELLED -> "it was cancelled";
        };
        StringBuilder sb = new StringBuilder("Your order is ")
                .append(s.name())
                .append(": ")
                .append(detail);
        if (f.riderAssigned() && f.distanceToDropM() != null && !s.isTerminal()) {
            sb.append(". The rider is about ")
                    .append(distance(f.distanceToDropM()))
                    .append(" from you");
        }
        return sb.append('.').toString();
    }

    private static String distance(double meters) {
        return meters >= 1000 ? String.format(Locale.ROOT, "%.1f km", meters / 1000.0) : Math.round(meters) + " m";
    }

    private static java.util.Optional<String> eta(OrderFacts f) {
        if (f.status().isTerminal()) {
            return java.util.Optional.empty();
        }
        Integer minutes = f.etaMinutes();
        return java.util.Optional.of(
                minutes == null
                        ? "I do not have an estimated arrival time for it yet."
                        : "The estimated arrival is in about " + minutes + " min.");
    }

    private static String delay(OrderFacts f) {
        DelayReason primary = f.primary();
        if (primary == DelayReason.NOT_LATE) {
            return f.status().isTerminal() ? "It is not delayed." : "It is not running late.";
        }
        String text = "It is running late: " + reason(primary, f) + ".";
        DelayReason secondary = f.secondary();
        if (secondary != null && secondary != primary) {
            text += " Also, " + reason(secondary, f) + ".";
        }
        return text;
    }

    private static String reason(DelayReason r, OrderFacts f) {
        return switch (r) {
            case PAYMENT_PENDING -> "the payment has not been completed yet";
            case RESTAURANT_ACCEPT_DELAY -> "the restaurant has not accepted the order yet";
            case RESTAURANT_PREP -> "the restaurant is taking longer than planned to prepare it";
            case OFFER_TIMEOUTS -> "the riders it was offered to did not respond in time";
            case NO_RIDER_AVAILABLE -> "no rider is available nearby right now";
            case HIGH_DEMAND -> "demand is high in your area";
            case RIDER_DELAYED -> riderDelay(f);
            case UNKNOWN -> "we cannot tell the exact cause yet";
            case NOT_LATE -> "it is on time";
        };
    }

    private static String riderDelay(OrderFacts f) {
        Object trigger = f.verdict().evidence().get("trigger");
        return switch (String.valueOf(trigger)) {
            case "RIDER_OFFLINE" -> "the assigned rider is offline";
            case "RIDER_STALLED" -> "the assigned rider has not moved for a while";
            case "ETA_GREW" -> "the estimated arrival has grown since the rider was assigned";
            default -> "the assigned rider is delayed";
        };
    }
}
