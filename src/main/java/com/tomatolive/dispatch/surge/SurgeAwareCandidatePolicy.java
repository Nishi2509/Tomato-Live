package com.tomatolive.dispatch.surge;

import com.tomatolive.dispatch.application.Candidate;
import com.tomatolive.dispatch.application.CandidatePolicy;
import com.tomatolive.dispatch.application.DispatchContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Widens the search radius with the surge level of the order's cell (ADR-0014). Ranking stays
 * nearest-first (the longest-waiting-first fairness comes from the job claim order), and the offer
 * timeout is untouched. At NORMAL, or when the level can not be read, it behaves exactly like the
 * default policy. Used when SURGE_ENABLED is on; otherwise {@code DefaultCandidatePolicy} is.
 */
@Component
@ConditionalOnProperty(prefix = "app.surge", name = "enabled", havingValue = "true", matchIfMissing = true)
class SurgeAwareCandidatePolicy implements CandidatePolicy {

    private static final Comparator<Candidate> NEAREST_FIRST =
            Comparator.comparingDouble(Candidate::distanceMeters).thenComparing(Candidate::riderId);

    private final SurgeQueries surge;

    SurgeAwareCandidatePolicy(SurgeQueries surge) {
        this.surge = surge;
    }

    @Override
    public String surgeLevel(String cell) {
        return surge.levelOf(cell).name();
    }

    @Override
    public List<Candidate> rank(DispatchContext context, List<Candidate> eligible) {
        return eligible.stream().sorted(NEAREST_FIRST).toList();
    }

    /** Each configured step, but never smaller than the level's minimum for that step. */
    @Override
    public List<Integer> radiusStepsMeters(DispatchContext context, List<Integer> configured) {
        List<Integer> minimums = SurgeLevel.parse(context.surgeLevel()).minRadiusStepsM();
        if (minimums.isEmpty()) {
            return configured;
        }
        List<Integer> out = new ArrayList<>(configured.size());
        for (int i = 0; i < configured.size(); i++) {
            int minimum = i < minimums.size() ? minimums.get(i) : minimums.get(minimums.size() - 1);
            out.add(Math.max(configured.get(i), minimum));
        }
        return out;
    }
}
