package com.tomatolive.dispatch.application;

import com.tomatolive.dispatch.infrastructure.JobRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** Dispatch meters (Architecture section 6). Recorded after commit so a rolled-back attempt counts nothing. */
@Component
public class DispatchMetrics {

    private final MeterRegistry registry;
    private final Timer timeToOffer;
    private final Timer timeToAssign;

    DispatchMetrics(MeterRegistry registry, JobRepository jobs) {
        this.registry = registry;
        this.timeToOffer = Timer.builder("dispatch.time_to_offer")
                .description("READY to first offer")
                .publishPercentiles(0.5, 0.95)
                .register(registry);
        this.timeToAssign = Timer.builder("dispatch.time_to_assign")
                .description("READY to accepted")
                .publishPercentiles(0.5, 0.95)
                .register(registry);
        Gauge.builder("dispatch.jobs.due", jobs, JobRepository::countDue)
                .description("Pending dispatch jobs that are due now")
                .register(registry);
    }

    /** {@code result} is created, expired, accepted, declined or withdrawn. */
    public void offer(String result) {
        registry.counter("dispatch.offers", "result", result).increment();
    }

    void timeToOffer(Duration d) {
        timeToOffer.record(d);
    }

    void timeToAssign(Duration d) {
        timeToAssign.record(d);
    }

    void constraintViolation() {
        registry.counter("dispatch.constraint_violations").increment();
    }

    void slotReleaseMismatch() {
        registry.counter("dispatch.slot_release_mismatch").increment();
    }

    void jobFailure() {
        registry.counter("dispatch.job.failures").increment();
    }
}
