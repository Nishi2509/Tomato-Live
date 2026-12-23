package com.tomatolive.rider.internal;

import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.shared.geo.GeoPoint;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps a history of rider positions in Postgres for delay classification, without a DB write per
 * ping: only riders with active orders, at most one sample per 30 s per rider, buffered in memory
 * and batch-inserted by a scheduled flush. Disabled by LOCATION_SAMPLING_ENABLED.
 */
@Component
class LocationSampler {

    private static final Logger log = LoggerFactory.getLogger(LocationSampler.class);
    static final Duration MIN_GAP = Duration.ofSeconds(30);
    private static final Duration RETENTION = Duration.ofDays(7);

    private record Sample(UUID riderId, Instant at, GeoPoint point) {}

    private final boolean enabled;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final Map<UUID, Instant> lastBuffered = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Sample> buffer = new ConcurrentLinkedQueue<>();

    LocationSampler(AppProperties props, Clock clock, JdbcTemplate jdbc) {
        this.enabled = props.locationSamplingEnabled();
        this.clock = clock;
        this.jdbc = jdbc;
    }

    /** Called on every applied ping of a rider that has active orders. Cheap and non-blocking. */
    void offer(UUID riderId, GeoPoint point, Instant at) {
        if (!enabled) {
            return;
        }
        Instant now = clock.instant();
        boolean[] take = {false};
        lastBuffered.compute(riderId, (id, last) -> {
            if (last == null || !now.isBefore(last.plus(MIN_GAP))) {
                take[0] = true;
                return now;
            }
            return last;
        });
        if (take[0]) {
            buffer.add(new Sample(riderId, at, point));
        }
    }

    @Scheduled(fixedDelayString = "${tomato.rider.sample-flush-interval:PT15S}")
    void flush() {
        List<Sample> batch = new ArrayList<>();
        Sample s;
        while ((s = buffer.poll()) != null) {
            batch.add(s);
        }
        Instant cutoff = clock.instant().minus(MIN_GAP);
        lastBuffered.values().removeIf(t -> t.isBefore(cutoff));
        if (batch.isEmpty()) {
            return;
        }
        try {
            // the EXISTS guard keeps one unknown rider id from failing the whole batch (FK)
            jdbc.batchUpdate(
                    "INSERT INTO rider_location_sample (rider_id, at, lat, lng)"
                            + " SELECT ?, ?, ?, ? WHERE EXISTS (SELECT 1 FROM rider WHERE id = ?)"
                            + " ON CONFLICT DO NOTHING",
                    batch,
                    500,
                    (ps, b) -> {
                        ps.setObject(1, b.riderId());
                        ps.setTimestamp(2, Timestamp.from(b.at()));
                        ps.setDouble(3, b.point().lat());
                        ps.setDouble(4, b.point().lng());
                        ps.setObject(5, b.riderId());
                    });
        } catch (RuntimeException e) {
            log.warn("location sample flush failed, {} samples dropped", batch.size(), e);
        }
    }

    @Scheduled(cron = "0 17 3 * * *")
    void purgeOld() {
        int n = jdbc.update(
                "DELETE FROM rider_location_sample WHERE at < ?",
                Timestamp.from(clock.instant().minus(RETENTION)));
        log.info("purged {} old rider location samples", n);
    }
}
