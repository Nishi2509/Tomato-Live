package com.tomatolive.dispatch.surge;

/**
 * Pure classification with hysteresis (ADR-0014): the level rises at once but falls only after
 * {@value #FALL_AFTER} consecutive lower readings, so a noisy ratio does not flap.
 */
final class SurgeClassifier {

    static final double BUSY_FROM = 1.0;
    static final double SURGE_FROM = 2.0;
    static final int FALL_AFTER = 3;

    /** {@code lowerStreak} counts consecutive readings below {@code level}; {@code highestLower} is the top one. */
    record State(SurgeLevel level, int lowerStreak, SurgeLevel highestLower) {
        static final State INITIAL = new State(SurgeLevel.NORMAL, 0, SurgeLevel.NORMAL);
    }

    private SurgeClassifier() {}

    static SurgeLevel classify(double ratio) {
        if (ratio >= SURGE_FROM) {
            return SurgeLevel.SURGE;
        }
        return ratio >= BUSY_FROM ? SurgeLevel.BUSY : SurgeLevel.NORMAL;
    }

    static State next(State previous, double ratio) {
        SurgeLevel raw = classify(ratio);
        if (raw.compareTo(previous.level()) >= 0) {
            return new State(raw, 0, SurgeLevel.NORMAL);
        }
        int streak = previous.lowerStreak() + 1;
        SurgeLevel top = previous.lowerStreak() == 0 || raw.compareTo(previous.highestLower()) > 0
                ? raw
                : previous.highestLower();
        if (streak >= FALL_AFTER) {
            // fall to the highest of the lower readings, not the last: BUSY, NORMAL, NORMAL is still BUSY
            return new State(top, 0, SurgeLevel.NORMAL);
        }
        return new State(previous.level(), streak, top);
    }
}
