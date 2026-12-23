package com.tomatolive.support.ask;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderView;
import com.tomatolive.support.delay.DelayReason;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Checks an LLM answer against what the tools returned (ADR-0015). It is deliberately strict: a
 * false alarm only costs a correct but plainer rule-based answer, a missed hallucination costs
 * the customer's trust. Anything that looks like a claim about status, ETA, distance, rider or
 * delay reason must agree with the {@link OrderFacts}; unverifiable specifics (clock times,
 * links, invented causes, rider names) are rejected outright.
 *
 * <p>A mention does not count as a claim when its clause is negated, conditional or about the
 * future ("not delivered yet", "will be picked up", "once it is ready"). Clauses are split at
 * punctuation and at "and", "but", "so", "though" and similar, so a negation never covers a second claim.
 */
@Component
class GroundingValidator {

    /** The violations found; empty means the answer is grounded. */
    record Result(List<String> violations) {
        boolean grounded() {
            return violations.isEmpty();
        }
    }

    static final int MAX_ANSWER_CHARS = 1200;

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern CLAUSE_SPLIT = Pattern.compile(
            "(?<![0-9])[.!?;:,\\n](?![0-9])|\\b(?:and|but|so|however|though|although|while|because)\\b", FLAGS);

    /**
     * Words that turn a mention into a non-claim: negation, future, condition. They only count
     * within {@link #NON_CLAIM_WINDOW} tokens before the mention, so "after checking I see it is
     * delivered" or "no worries it has been delivered" stay claims. "to be" counts only when it
     * sits directly before the mention ("ready to be picked up").
     */
    private static final Pattern NON_CLAIM = Pattern.compile(
            "\\b(?:not|never|until|once|whenever|will|would|shall|soon|going to|should|"
                    + "unless|can be|might|neither|nor|without|instead of)\\b|n't\\b|\\bno (?:riders?|drivers?|couriers?|one)\\b|\\bto be$",
            FLAGS);

    /**
     * Cancellers for "a rider is assigned" claims. Wider than {@link #NON_CLAIM}: "no rider
     * assigned yet", "waiting for a rider to be assigned" and "looking for a rider" all say the
     * opposite of the claim.
     */
    private static final Pattern RIDER_NON_CLAIM = Pattern.compile(
            "\\b(?:not|no|never|yet|until|once|whenever|will|would|shall|soon|going to|should|unless|can be|might|"
                    + "neither|nor|without|instead of|to be|waiting for|looking for|searching for)\\b|n't\\b",
            FLAGS);

    /** Where a new statement starts inside a comma-less run, so a negation before it does not reach past it. */
    private static final Pattern SUBJECT_VERB =
            Pattern.compile("\\b(?:it|it's|order|he|she|they)\\s+(?:is|was|has|had|were|are)\\b", FLAGS);

    private static final int NON_CLAIM_WINDOW = 4;

    private static final Pattern PAST_MARKER =
            Pattern.compile("\\b(?:was|were|has been|had been|have been|already|earlier|previously|got)\\b", FLAGS);

    private static final Map<OrderStatus, Pattern> STATUS_WORDS = new EnumMap<>(OrderStatus.class);

    static {
        STATUS_WORDS.put(
                OrderStatus.PLACED,
                p(
                        "(?<!you )(?<!we )(?<!you've )(?<!you have )\\bplaced\\b|awaiting (?:payment|acceptance|confirmation|the restaurant)"
                                + "|waiting for (?:payment|the restaurant)"));
        STATUS_WORDS.put(
                OrderStatus.ACCEPTED,
                p(
                        "\\baccepted\\b|being prepared|being made|being cooked|\\bpreparing\\b|\\bis cooking\\b|in preparation"));
        STATUS_WORDS.put(
                OrderStatus.READY,
                p("\\bready\\b|waiting for (?:a )?(?:rider|driver|courier)|awaiting (?:a )?(?:rider|driver|courier)"));
        STATUS_WORDS.put(
                OrderStatus.PICKED_UP,
                p(
                        "picked\\s+(?:\\w+\\s+){0,2}up|\\bpicked_up\\b|\\bdispatched\\b|left the restaurant|\\bout with\\b|on (?:the|its|his|her|their|your) way|out for delivery|\\ben route\\b"
                                + "|heading (?:to you|your way|towards you)|\\bcollected\\b|on its route"));
        STATUS_WORDS.put(
                OrderStatus.DELIVERED,
                p(
                        "\\bdelivered\\b|order (?:is|was|has been) complete[d]?\\b|at your door(?:step)?\\b|\\bhas arrived\\b|\\bhave arrived\\b|\\barrived\\b|handed (?:over|off)|dropped off|reached you"));
        STATUS_WORDS.put(OrderStatus.CANCELLED, p("\\bcancel+ed\\b|\\bcancelled\\b|\\bcanceled\\b"));
    }

    private static final Map<DelayReason, Pattern> REASON_WORDS = new EnumMap<>(DelayReason.class);

    static {
        REASON_WORDS.put(
                DelayReason.PAYMENT_PENDING,
                p(
                        "payment_pending|payment (?:is |has |was )?(?:pending|incomplete|failed|not (?:been )?(?:completed|received|confirmed|made))"
                                + "|\\bunpaid\\b|not (?:yet )?paid|awaiting payment|waiting for payment"));
        REASON_WORDS.put(
                DelayReason.RESTAURANT_ACCEPT_DELAY,
                p(
                        "restaurant_accept_delay|(?:restaurant|kitchen) (?:has not|hasn't|have not|did not|didn't|is yet to|yet to|has yet to) (?:yet )?(?:accept|confirm|respond)"
                                + "|not (?:yet )?accepted by the restaurant|waiting for the restaurant to (?:accept|confirm)"));
        REASON_WORDS.put(
                DelayReason.RESTAURANT_PREP,
                p(
                        "restaurant_prep|(?:restaurant|kitchen)\\b[^.]{0,40}(?:taking longer|is slow|is busy|running behind|delayed)"
                                + "|preparation (?:is )?(?:taking|delayed|running)|taking (?:longer|too long) to (?:prepare|cook|make)"
                                + "|food is taking longer"));
        REASON_WORDS.put(
                DelayReason.OFFER_TIMEOUTS,
                p(
                        "offer_timeouts|(?:did not|didn't|not) respond|(?:declined|ignored|timed out|expired) offers?"
                                + "|offers? (?:expired|timed out|were not accepted)|no one accepted|riders? (?:did not|didn't|haven't|have not) accept"));
        REASON_WORDS.put(
                DelayReason.NO_RIDER_AVAILABLE,
                p(
                        "no_rider_available|\\bno (?:riders?|delivery partners?|couriers?|drivers?)\\b[^.]{0,20}(?:available|nearby|found|free)"
                                + "|(?:unable|couldn't|could not|can't|cannot) (?:to )?(?:find|assign) (?:a )?(?:rider|driver|courier)"
                                + "|(?:looking|searching) for (?:a )?(?:rider|driver|courier)"));
        REASON_WORDS.put(
                DelayReason.HIGH_DEMAND,
                p(
                        "high_demand|high demand|demand is high|heavy demand|\\bsurge\\b|peak (?:time|hours?)|busy (?:period|area|time)|many orders"));
        REASON_WORDS.put(
                DelayReason.RIDER_DELAYED,
                p(
                        "rider_delayed|(?:rider|driver|courier)\\b[^.]{0,20}(?:delayed|stuck|stopped|stalled|offline|not moving|running late|slow)"
                                + "|(?:delayed|stalled|offline) (?:rider|driver|courier)"));
    }

    /** Causes we cannot know: rejected whatever the classifier said. */
    private static final Pattern INVENTED_CAUSE =
            p("\\b(?:traffic|weather|rain|storm|flood|accident|puncture|breakdown|broke down|flat tyre|flat tire|strike"
                    + "|holiday|festival|road ?block|vehicle|fuel|petrol|lunch rush|power cut|outage)\\b");

    private static final Pattern LATE_WORDS =
            p("\\b(?:late|delayed|delay|behind schedule|overdue|running behind|taking longer)\\b");

    private static final Pattern ON_TIME_CLAIM =
            p("\\b(?:on time|on schedule|no delay|not (?:late|delayed|running late))\\b");

    private static final Pattern RIDER_ASSIGNED_CLAIM = p(
            "\\b(?:rider|driver|courier|delivery (?:partner|agent|executive))\\b"
                    + "[^.]{0,40}\\b(?:assigned|allocated|accepted|picking|heading|on (?:the|his|her|their) way|bringing|delivering|arrived)\\b");

    /** A rider mentioned by name. The tools never return a name, so any name is made up. */
    private static final Pattern RIDER_NAME = Pattern.compile(
            "(?i:\\b(?:rider|driver|courier|delivery (?:partner|agent|executive)))\\s*(?:,|:|-|is|named|called|name is)?\\s*"
                    + "(?:named\\s+|called\\s+)?([A-Z][a-z]{2,})\\b|\\b(?:named|called)\\s+([A-Z][a-z]{2,})\\b");

    private static final Set<String> NOT_NAMES = Set.of(
            "The",
            "Your",
            "Our",
            "Has",
            "Was",
            "Will",
            "Not",
            "Online",
            "Offline",
            "Delayed",
            "Assigned",
            "Available",
            "Currently",
            "Also",
            "Last",
            "Now",
            "Still",
            "Then",
            "This",
            "That",
            "Their",
            "His",
            "Her",
            "Per");

    private static final Pattern DURATION =
            p("(?<![\\w.])(\\d+(?:\\.\\d+)?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve"
                    + "|fifteen|twenty|thirty|forty|fifty|sixty)(?:\\s*(?:-|\\u2013|to)\\s*(\\d+(?:\\.\\d+)?))?\\s*"
                    + "(minutes?|mins?|hours?|hrs?|seconds?|secs?)\\b");

    private static final Pattern WORD_DURATION =
            p("\\b(?:an|one) hour\\b|\\bhalf an hour\\b|\\ba quarter of an hour\\b");

    private static final Pattern AGE_AFTER = p("^\\s*(?:ago|late|overdue|behind|old|so far|already)\\b");

    private static final Pattern AGE_BEFORE = p(
            "\\b(?:for|been|since|waiting|waited|took|taken|takes?|needs?|requires?|by|past|over|last|prep(?:aration)? time)"
                    + "\\s*(?:about|around|approximately|roughly|almost|nearly|over|more than)?\\s*$");

    private static final Pattern DISTANCE =
            p("(?<![\\w.])(\\d+(?:\\.\\d+)?)\\s*(km|kilomet(?:er|re)s?|m|meters?|metres?)\\b");

    private static final Pattern CLOCK_TIME = p("\\b\\d{1,2}:\\d{2}\\b|\\b\\d{1,2}\\s*(?:am|pm)\\b");

    private static final Pattern LINK = p("https?://|www\\.");

    private static final Map<String, Integer> NUMBER_WORDS = Map.ofEntries(
            Map.entry("one", 1),
            Map.entry("two", 2),
            Map.entry("three", 3),
            Map.entry("four", 4),
            Map.entry("five", 5),
            Map.entry("six", 6),
            Map.entry("seven", 7),
            Map.entry("eight", 8),
            Map.entry("nine", 9),
            Map.entry("ten", 10),
            Map.entry("eleven", 11),
            Map.entry("twelve", 12),
            Map.entry("fifteen", 15),
            Map.entry("twenty", 20),
            Map.entry("thirty", 30),
            Map.entry("forty", 40),
            Map.entry("fifty", 50),
            Map.entry("sixty", 60));

    Result validate(String answer, OrderFacts facts) {
        List<String> violations = new ArrayList<>();
        if (answer == null || answer.isBlank()) {
            return new Result(List.of("empty_answer"));
        }
        if (answer.length() > MAX_ANSWER_CHARS) {
            violations.add("answer_too_long");
        }
        String text = answer.replace('\u2019', '\'').replace('\u2018', '\'');
        if (LINK.matcher(text).find()) {
            violations.add("contains_link");
        }
        if (CLOCK_TIME.matcher(text).find()) {
            violations.add("clock_time");
        }
        checkRiderNames(text, violations);
        checkDurations(text, facts, violations);
        checkDistances(text, facts, violations);
        List<String> clauses = clauses(text);
        for (String clause : clauses) {
            checkStatus(clause, facts, violations);
            checkReasons(clause, facts, violations);
            checkLateness(clause, facts, violations);
            checkRider(clause, facts, violations);
        }
        if (INVENTED_CAUSE.matcher(text).find()) {
            violations.add("invented_cause");
        }
        return new Result(violations.stream().distinct().toList());
    }

    // status

    private static void checkStatus(String clause, OrderFacts facts, List<String> out) {
        OrderStatus current = facts.status();
        for (Map.Entry<OrderStatus, Pattern> e : STATUS_WORDS.entrySet()) {
            OrderStatus claimed = e.getKey();
            if (claimed == current || !claims(e.getValue(), clause)) {
                continue;
            }
            // an earlier step may be mentioned in the past tense, but only if the order really went through it
            boolean earlier = claimed != OrderStatus.CANCELLED
                    && claimed.ordinal() < current.ordinal()
                    && reached(facts.order(), claimed);
            if (earlier && PAST_MARKER.matcher(clause).find()) {
                continue;
            }
            out.add("status_mismatch:" + claimed + "_but_" + current);
        }
    }

    private static boolean reached(OrderView o, OrderStatus status) {
        return switch (status) {
            case PLACED -> o.placedAt() != null;
            case ACCEPTED -> o.acceptedAt() != null;
            case READY -> o.readyAt() != null;
            case PICKED_UP -> o.pickedUpAt() != null;
            case DELIVERED -> o.deliveredAt() != null;
            case CANCELLED -> o.cancelledAt() != null;
        };
    }

    // delay reasons

    private static void checkReasons(String clause, OrderFacts facts, List<String> out) {
        for (Map.Entry<DelayReason, Pattern> e : REASON_WORDS.entrySet()) {
            DelayReason mentioned = e.getKey();
            if (!claims(e.getValue(), clause)) {
                continue;
            }
            if (mentioned != facts.primary() && mentioned != facts.secondary()) {
                out.add("reason_mismatch:" + mentioned);
            }
        }
    }

    private static void checkLateness(String clause, OrderFacts facts, List<String> out) {
        if (facts.verdict().late()) {
            if (ON_TIME_CLAIM.matcher(clause).find()) {
                out.add("says_on_time_but_late");
            }
        } else if (claims(LATE_WORDS, clause)) {
            out.add("says_late_but_on_time");
        }
    }

    private static void checkRider(String clause, OrderFacts facts, List<String> out) {
        if (!facts.riderAssigned() && claims(RIDER_ASSIGNED_CLAIM, clause, RIDER_NON_CLAIM, true)) {
            out.add("rider_not_assigned");
        }
    }

    private static void checkRiderNames(String text, List<String> out) {
        Matcher m = RIDER_NAME.matcher(text);
        while (m.find()) {
            String name = m.group(1) != null ? m.group(1) : m.group(2);
            if (!NOT_NAMES.contains(name)) {
                out.add("rider_name_not_in_tools");
                return;
            }
        }
    }

    // numbers

    private static void checkDurations(String text, OrderFacts facts, List<String> out) {
        String lower = text.toLowerCase(Locale.ROOT);
        List<Double> etas = facts.etaSeconds() == null ? List.of() : List.of(facts.etaSeconds() / 60.0);
        List<Double> ages = agesAndEvidence(facts);
        Matcher m = DURATION.matcher(lower);
        while (m.find()) {
            double scale = scale(m.group(3));
            double low = number(m.group(1)) * scale;
            double high = m.group(2) == null ? low : Double.parseDouble(m.group(2)) * scale;
            // "placed 25 minutes ago" is checked against the timestamps; every other figure is an arrival estimate
            List<Double> allowed = isAge(lower, m.start(), m.end()) ? ages : etas;
            if (high < low || high - low > 10 || !matchesAny(low, high, allowed)) {
                out.add("duration_not_in_tools:" + m.group().trim());
            }
        }
        Matcher w = WORD_DURATION.matcher(lower);
        while (w.find()) {
            double minutes = w.group().contains("half") ? 30 : w.group().contains("quarter") ? 15 : 60;
            List<Double> allowed = isAge(lower, w.start(), w.end()) ? ages : etas;
            if (!matchesAny(minutes, minutes, allowed)) {
                out.add("duration_not_in_tools:" + w.group());
            }
        }
    }

    private static boolean isAge(String lower, int start, int end) {
        String before = lower.substring(Math.max(0, start - 40), start);
        String after = lower.substring(end, Math.min(lower.length(), end + 20));
        return AGE_AFTER.matcher(after).find() || AGE_BEFORE.matcher(before).find();
    }

    private static boolean matchesAny(double low, double high, List<Double> allowed) {
        for (double a : allowed) {
            double tol = Math.max(2.0, a * 0.2);
            if (a + tol >= low && a - tol <= high) {
                return true;
            }
        }
        return false;
    }

    /** The durations the tools make quotable besides the ETA: time since each timestamp, prep time, evidence. */
    private static List<Double> agesAndEvidence(OrderFacts facts) {
        List<Double> allowed = new ArrayList<>();
        OrderView o = facts.order();
        allowed.add((double) o.prepMinutes());
        for (Instant t : new Instant[] {
            o.placedAt(), o.paidAt(), o.acceptedAt(), o.readyAt(), o.assignedAt(), o.pickedUpAt(), o.promisedAt()
        }) {
            if (t != null) {
                allowed.add(Math.abs(Duration.between(t, facts.now()).toSeconds()) / 60.0);
            }
        }
        if (o.promisedAt() != null && o.placedAt() != null) {
            allowed.add(Math.abs(Duration.between(o.placedAt(), o.promisedAt()).toSeconds()) / 60.0);
        }
        facts.verdict().evidence().forEach((key, value) -> {
            if (value instanceof Number n) {
                if (key.endsWith("_seconds")) {
                    allowed.add(Math.abs(n.doubleValue()) / 60.0);
                } else if (key.endsWith("_minutes")) {
                    allowed.add(Math.abs(n.doubleValue()));
                }
            }
        });
        return allowed;
    }

    private static void checkDistances(String text, OrderFacts facts, List<String> out) {
        Matcher m = DISTANCE.matcher(text);
        while (m.find()) {
            String unit = m.group(2).toLowerCase(Locale.ROOT);
            double meters = Double.parseDouble(m.group(1)) * (unit.startsWith("k") ? 1000 : 1);
            Double actual = facts.distanceToDropM();
            if (actual == null || Math.abs(meters - actual) > Math.max(150, actual * 0.2)) {
                out.add("distance_not_in_tools:" + m.group().trim());
            }
        }
    }

    // helpers

    private static double number(String s) {
        Integer word = NUMBER_WORDS.get(s.toLowerCase(Locale.ROOT));
        return word != null ? word : Double.parseDouble(s);
    }

    private static double scale(String unit) {
        String u = unit.toLowerCase(Locale.ROOT);
        if (u.startsWith("h")) {
            return 60;
        }
        return u.startsWith("s") ? 1.0 / 60 : 1;
    }

    private static boolean claims(Pattern pattern, String clause) {
        return claims(pattern, clause, NON_CLAIM, false);
    }

    /** @param negationInsideCancels whether a canceller inside the match itself ("has not been assigned") makes it a non-claim */
    private static boolean claims(Pattern pattern, String clause, Pattern canceller, boolean negationInsideCancels) {
        Matcher m = pattern.matcher(clause);
        while (m.find()) {
            boolean cancelled =
                    canceller.matcher(window(clause.substring(0, m.start()))).find()
                            || (negationInsideCancels
                                    && canceller.matcher(m.group()).find());
            if (!cancelled) {
                return true;
            }
        }
        return false;
    }

    /** The last few tokens before a mention, cut at the start of the latest "it was"-style statement. */
    private static String window(String before) {
        Matcher m = SUBJECT_VERB.matcher(before);
        int start = 0;
        while (m.find()) {
            // "once it is picked up": the canceller belongs to this statement, so do not cut after it
            String[] head = before.substring(0, m.start()).strip().split("\\s+");
            if (!NON_CLAIM.matcher(head[head.length - 1]).find()) {
                start = m.start();
            }
        }
        String[] tokens = before.substring(start).strip().split("\\s+");
        int from = Math.max(0, tokens.length - NON_CLAIM_WINDOW);
        return String.join(" ", Arrays.copyOfRange(tokens, from, tokens.length));
    }

    private static List<String> clauses(String text) {
        return List.of(CLAUSE_SPLIT.split(text.toLowerCase(Locale.ROOT))).stream()
                .filter(c -> !c.isBlank())
                .toList();
    }

    private static Pattern p(String regex) {
        return Pattern.compile(regex, FLAGS);
    }
}
