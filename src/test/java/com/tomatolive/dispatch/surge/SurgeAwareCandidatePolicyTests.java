package com.tomatolive.dispatch.surge;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.dispatch.application.Candidate;
import com.tomatolive.dispatch.application.DispatchContext;
import com.tomatolive.shared.geo.GeoPoint;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SurgeAwareCandidatePolicyTests {

    private static final List<Integer> CONFIGURED = List.of(2000, 4000, 6000);
    private static final GeoPoint P = new GeoPoint(12.97, 77.59);

    private static SurgeQueries fixed(SurgeLevel level) {
        return new SurgeQueries() {
            @Override
            public SurgeLevel levelOf(String cell) {
                return level;
            }

            @Override
            public List<SurgeSnapshot> cells() {
                return List.of();
            }
        };
    }

    private static DispatchContext ctx(SurgeLevel level) {
        return new DispatchContext(UUID.randomUUID(), P, "tdr1v", level.name());
    }

    @Test
    void normalKeepsTheConfiguredSteps() {
        var policy = new SurgeAwareCandidatePolicy(fixed(SurgeLevel.NORMAL));
        assertThat(policy.radiusStepsMeters(ctx(SurgeLevel.NORMAL), CONFIGURED)).isEqualTo(CONFIGURED);
    }

    @Test
    void busyAndSurgeWidenTheSteps() {
        var policy = new SurgeAwareCandidatePolicy(fixed(SurgeLevel.BUSY));
        assertThat(policy.radiusStepsMeters(ctx(SurgeLevel.BUSY), CONFIGURED)).containsExactly(3000, 5000, 8000);
        assertThat(policy.radiusStepsMeters(ctx(SurgeLevel.SURGE), CONFIGURED)).containsExactly(4000, 7000, 10000);
    }

    @Test
    void neverNarrowsAWiderConfiguration() {
        var policy = new SurgeAwareCandidatePolicy(fixed(SurgeLevel.SURGE));
        assertThat(policy.radiusStepsMeters(ctx(SurgeLevel.SURGE), List.of(5000, 9000, 20000)))
                .containsExactly(5000, 9000, 20000);
    }

    @Test
    void moreConfiguredStepsThanTheTableReuseTheLastMinimum() {
        var policy = new SurgeAwareCandidatePolicy(fixed(SurgeLevel.SURGE));
        assertThat(policy.radiusStepsMeters(ctx(SurgeLevel.SURGE), List.of(1000, 2000, 3000, 5000)))
                .containsExactly(4000, 7000, 10000, 10000);
    }

    @Test
    void unknownLevelIsNormal() {
        var policy = new SurgeAwareCandidatePolicy(fixed(SurgeLevel.NORMAL));
        DispatchContext weird = new DispatchContext(UUID.randomUUID(), P, "x", "WHATEVER");
        assertThat(policy.radiusStepsMeters(weird, CONFIGURED)).isEqualTo(CONFIGURED);
    }

    @Test
    void ranksNearestFirstAtEveryLevel() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<Candidate> eligible = List.of(new Candidate(a, 900, 2), new Candidate(b, 300, 1));
        for (SurgeLevel level : SurgeLevel.values()) {
            var policy = new SurgeAwareCandidatePolicy(fixed(level));
            assertThat(policy.rank(ctx(level), eligible))
                    .extracting(Candidate::riderId)
                    .containsExactly(b, a);
        }
    }

    @Test
    void levelNameComesFromTheQueries() {
        assertThat(new SurgeAwareCandidatePolicy(fixed(SurgeLevel.SURGE)).surgeLevel("c"))
                .isEqualTo("SURGE");
    }
}
