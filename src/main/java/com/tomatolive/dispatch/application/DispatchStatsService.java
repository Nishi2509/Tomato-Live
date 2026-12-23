package com.tomatolive.dispatch.application;

import com.tomatolive.dispatch.infrastructure.JobRepository;
import com.tomatolive.dispatch.infrastructure.OfferRepository;
import com.tomatolive.dispatch.infrastructure.StatsRepository;
import com.tomatolive.dispatch.infrastructure.StatsRepository.Percentiles;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DispatchStatsService {

    /** The admin stats snapshot; the two violation counts must be 0. */
    public record Stats(
            long jobsPending,
            long offersPending,
            long doubleAssignments,
            long ridersOverCapacity,
            Long timeToOfferP50Ms,
            Long timeToOfferP95Ms,
            Long timeToAssignP50Ms,
            Long timeToAssignP95Ms) {}

    private final JobRepository jobs;
    private final OfferRepository offers;
    private final StatsRepository stats;

    DispatchStatsService(JobRepository jobs, OfferRepository offers, StatsRepository stats) {
        this.jobs = jobs;
        this.offers = offers;
        this.stats = stats;
    }

    @Transactional(readOnly = true)
    public Stats snapshot() {
        Percentiles toOffer = stats.timeToOffer();
        Percentiles toAssign = stats.timeToAssign();
        return new Stats(
                jobs.countPending(),
                offers.countPending(),
                stats.doubleAssignments(),
                stats.ridersOverCapacity(),
                toOffer.p50Ms(),
                toOffer.p95Ms(),
                toAssign.p50Ms(),
                toAssign.p95Ms());
    }
}
