package com.tomatolive.dispatch.application;

import java.util.List;

/**
 * Extension point for assignment strategy (surge in T-020, batching in T-021). Policies only order
 * candidates; they never decide capacity. The authoritative guard is {@code RiderCapacity.reserve},
 * which the worker tries in the returned order.
 */
public interface CandidatePolicy {

    /** Eligible candidates, best first. The input is already nearest-first. */
    List<Candidate> rank(DispatchContext context, List<Candidate> eligible);

    /**
     * Surge level name of an order's cell (NORMAL, BUSY, SURGE), recorded on the offer. Must never
     * throw: a policy that can not tell answers NORMAL.
     */
    default String surgeLevel(String cell) {
        return DispatchContext.NORMAL;
    }

    /** Search radii in metres, tried in order until somebody can be reserved. */
    default List<Integer> radiusStepsMeters(DispatchContext context, List<Integer> configured) {
        return configured;
    }
}
