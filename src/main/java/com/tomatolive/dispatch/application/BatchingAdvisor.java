package com.tomatolive.dispatch.application;

import java.util.List;
import java.util.UUID;

/**
 * Batching hooks for the dispatch engine (ADR-0014, T-021). It only decides who is a candidate and
 * how candidates rank; the capacity reservation is still the guarded {@code RiderCapacity.reserve}.
 * Everything here reads; nothing writes a rider, offer, order or job row. The real implementation
 * is active when BATCHING_ENABLED is on, otherwise {@link NoBatching} keeps the T-011/T-020 behaviour.
 */
public interface BatchingAdvisor {

    /**
     * Drops loaded riders whose held order is not compatible with this one, and flags the loaded
     * riders that stay as batched candidates. Riders with nothing held pass through unchanged.
     */
    List<Candidate> filter(DispatchContext context, List<Candidate> eligible);

    /** Re-orders the policy's ranking so batched candidates get the level's distance factor. */
    List<Candidate> rerank(DispatchContext context, List<Candidate> ranked);

    /** After the commit of an accept, a delivery or a cancel: recompute (or clear) the rider's route. Never throws. */
    void routeChanged(UUID riderId);
}
