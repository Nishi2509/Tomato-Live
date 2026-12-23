package com.tomatolive.support.delay;

import java.util.Map;

/**
 * The output of {@link DelayClassifier}: the first matching reason, an optional surge reason, and
 * the concrete values (timestamps, counts, thresholds) that triggered the rule. The evidence keys
 * are snake_case and the values are strings (ISO-8601 instants), numbers or booleans, so it can
 * be stored as JSON and quoted as facts.
 */
public record DelayVerdict(DelayReason primary, DelayReason secondary, Map<String, Object> evidence) {

    public boolean late() {
        return primary != DelayReason.NOT_LATE;
    }
}
