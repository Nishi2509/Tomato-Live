package com.tomatolive.dispatch.application;

import java.util.Comparator;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Nearest rider first; the rider id breaks exact ties so the order is deterministic. Used only when
 * SURGE_ENABLED=false (the surge-aware policy takes over otherwise), so that run is exactly T-011.
 */
@Component
@ConditionalOnProperty(prefix = "app.surge", name = "enabled", havingValue = "false")
class DefaultCandidatePolicy implements CandidatePolicy {

    private static final Comparator<Candidate> NEAREST_FIRST =
            Comparator.comparingDouble(Candidate::distanceMeters).thenComparing(Candidate::riderId);

    @Override
    public List<Candidate> rank(DispatchContext context, List<Candidate> eligible) {
        return eligible.stream().sorted(NEAREST_FIRST).toList();
    }
}
