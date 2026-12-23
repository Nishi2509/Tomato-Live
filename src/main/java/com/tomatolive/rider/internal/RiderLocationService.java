package com.tomatolive.rider.internal;

import com.tomatolive.rider.RiderMoved;
import com.tomatolive.shared.geo.GeoPoint;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/** Location ingestion. No database access on this path (ADR-0009), and deliberately not transactional. */
@Service
class RiderLocationService {

    /** A client clock ahead of ours by more than this is treated as "now". */
    private static final Duration MAX_FUTURE_SKEW = Duration.ofSeconds(60);

    record PingOutcome(Instant ts, boolean online) {}

    private final LocationStore store;
    private final LocationSampler sampler;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    RiderLocationService(LocationStore store, LocationSampler sampler, ApplicationEventPublisher events, Clock clock) {
        this.store = store;
        this.sampler = sampler;
        this.events = events;
        this.clock = clock;
    }

    PingOutcome ping(UUID riderId, GeoPoint point, Double heading, Double speed, Instant clientTs) {
        Instant now = clock.instant();
        Instant ts = clientTs == null || clientTs.isAfter(now.plus(MAX_FUTURE_SKEW)) ? now : clientTs;
        LocationStore.PingResult r = store.ping(riderId, point, heading, speed, ts);
        if (r.applied()) {
            events.publishEvent(new RiderMoved(riderId, point, heading, speed, ts, r.activeOrderIds()));
            if (!r.activeOrderIds().isEmpty()) {
                sampler.offer(riderId, point, ts);
            }
        }
        // a ping that was just accepted makes the rider online by definition
        return new PingOutcome(ts, true);
    }
}
