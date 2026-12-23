package com.tomatolive.dispatch.surge;

import java.util.List;

/**
 * The three levels and what each one changes (ADR-0014 table). The offer timeout is deliberately
 * absent: it stays 30 s at every level. The batching and ranking values are for T-021, the ETA
 * buffer for tracking.
 */
public enum SurgeLevel {
    // Radius steps are minimums: the configured steps are never narrowed, so NORMAL changes nothing.
    NORMAL(List.of(), 1.0, 2.0, 1.0, 2),
    BUSY(List.of(3000, 5000, 8000), 1.5, 3.0, 0.7, 4),
    SURGE(List.of(4000, 7000, 10000), 2.0, 4.0, 0.5, 7);

    private final List<Integer> minRadiusStepsM;
    private final double batchPickupKm;
    private final double batchDropKm;
    private final double batchRankFactor;
    private final int etaBufferMinutes;

    SurgeLevel(
            List<Integer> minRadiusStepsM,
            double batchPickupKm,
            double batchDropKm,
            double batchRankFactor,
            int etaBufferMinutes) {
        this.minRadiusStepsM = minRadiusStepsM;
        this.batchPickupKm = batchPickupKm;
        this.batchDropKm = batchDropKm;
        this.batchRankFactor = batchRankFactor;
        this.etaBufferMinutes = etaBufferMinutes;
    }

    /** Smallest radius (metres) of the n-th search step at this level; empty for NORMAL. */
    public List<Integer> minRadiusStepsM() {
        return minRadiusStepsM;
    }

    /** Batching: a new order may join if its pickup is within this many km of the anchor. */
    public double batchPickupKm() {
        return batchPickupKm;
    }

    /** Batching: ... and its drop-off within this many km of the other order's drop-off. */
    public double batchDropKm() {
        return batchDropKm;
    }

    /** Batching: distance multiplier for batch candidates when ranking (lower = preferred). */
    public double batchRankFactor() {
        return batchRankFactor;
    }

    /** Minutes added to the ETA shown to the customer before a rider is assigned. */
    public int etaBufferMinutes() {
        return etaBufferMinutes;
    }

    /** Never throws: anything unknown is NORMAL. */
    public static SurgeLevel parse(String value) {
        if (value != null) {
            for (SurgeLevel l : values()) {
                if (l.name().equals(value)) {
                    return l;
                }
            }
        }
        return NORMAL;
    }
}
