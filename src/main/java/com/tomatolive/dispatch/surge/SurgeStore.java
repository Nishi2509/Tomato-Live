package com.tomatolive.dispatch.surge;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * The {@code surge:cell:{geohash}} hashes (level, ratio, demand, supply, at; TTL 30 s). The
 * calculator is the only writer. A missing key means NORMAL, so an outage or a stopped calculator
 * degrades to plain nearest-first dispatch after at most 30 s.
 */
@Component
class SurgeStore implements SurgeQueries {

    static final String PREFIX = "surge:cell:";
    static final Duration TTL = Duration.ofSeconds(30);
    private static final Logger log = LoggerFactory.getLogger(SurgeStore.class);

    private final StringRedisTemplate redis;

    SurgeStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void write(SurgeSnapshot s) {
        String key = PREFIX + s.cell();
        redis.opsForHash()
                .putAll(
                        key,
                        Map.of(
                                "level", s.level().name(),
                                "ratio", Double.toString(s.ratio()),
                                "demand", Double.toString(s.demand()),
                                "supply", Integer.toString(s.supply()),
                                "at", Long.toString(s.at().toEpochMilli())));
        redis.expire(key, TTL);
    }

    @Override
    public SurgeLevel levelOf(String cell) {
        if (cell == null) {
            return SurgeLevel.NORMAL;
        }
        try {
            Object level = redis.opsForHash().get(PREFIX + cell, "level");
            return SurgeLevel.parse(level == null ? null : level.toString());
        } catch (RuntimeException e) {
            // dispatch must not depend on this lookup
            log.warn("surge level of cell {} unreadable, using NORMAL: {}", cell, e.toString());
            return SurgeLevel.NORMAL;
        }
    }

    @Override
    public List<SurgeSnapshot> cells() {
        List<SurgeSnapshot> out = new ArrayList<>();
        try (Cursor<String> keys = redis.scan(
                ScanOptions.scanOptions().match(PREFIX + "*").count(200).build())) {
            while (keys.hasNext()) {
                String key = keys.next();
                Map<Object, Object> h = redis.opsForHash().entries(key);
                if (h.isEmpty()) {
                    continue; // expired between the scan and the read
                }
                out.add(new SurgeSnapshot(
                        key.substring(PREFIX.length()),
                        SurgeLevel.parse((String) h.get("level")),
                        number(h.get("ratio")),
                        number(h.get("demand")),
                        (int) number(h.get("supply")),
                        Instant.ofEpochMilli((long) number(h.get("at")))));
            }
        } catch (RuntimeException e) {
            log.warn("surge cells unreadable: {}", e.toString());
            return List.of();
        }
        out.sort(Comparator.comparingDouble(SurgeSnapshot::ratio).reversed().thenComparing(SurgeSnapshot::cell));
        return out;
    }

    private static double number(Object v) {
        try {
            return v == null ? 0 : Double.parseDouble(v.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
