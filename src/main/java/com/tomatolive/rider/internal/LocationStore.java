package com.tomatolive.rider.internal;

import com.tomatolive.rider.NearbyRider;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.rider.RiderPosition;
import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.shared.geo.GeoPoint;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.redis.connection.RedisGeoCommands.DistanceUnit;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Component;

/**
 * Redis side of the rider module: keys geo:riders, presence:riders, rider:{id}:loc,
 * rider:{id}:orders (ADR-0009). Time comes from the injected {@link Clock}, passed into the scripts,
 * so tests are deterministic and all readers agree with the writer; across app instances the
 * (NTP-synced) clocks are assumed to differ by far less than the 60 s threshold.
 */
@Component
class LocationStore implements RiderLocator {

    static final String GEO = "geo:riders";
    static final String PRESENCE = "presence:riders";
    private static final int SWEEP_BATCH = 500;

    /** Result of one ping script call. */
    record PingResult(boolean applied, List<UUID> activeOrderIds) {}

    /** A rider removed by the sweeper. */
    record Swept(UUID riderId, Instant lastSeen) {}

    @SuppressWarnings({"rawtypes"})
    private final DefaultRedisScript<List> pingScript = script("redis/ping.lua");

    @SuppressWarnings({"rawtypes"})
    private final DefaultRedisScript<List> sweepScript = script("redis/offline-sweep.lua");

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final Duration offlineAfter;

    LocationStore(StringRedisTemplate redis, Clock clock, AppProperties props) {
        this.redis = redis;
        this.clock = clock;
        this.offlineAfter = Duration.ofSeconds(props.dispatch().riderOfflineAfterSeconds());
    }

    @SuppressWarnings({"rawtypes"})
    private static DefaultRedisScript<List> script(String path) {
        DefaultRedisScript<List> s = new DefaultRedisScript<>();
        s.setLocation(new ClassPathResource(path));
        s.setResultType(List.class);
        return s;
    }

    static final double GEO_MAX_LAT = 85.05112878;

    @SuppressWarnings("unchecked")
    PingResult ping(UUID riderId, GeoPoint p, Double heading, Double speed, Instant ts) {
        String id = riderId.toString();
        List<Object> r = (List<Object>) redis.execute(
                pingScript,
                List.of(GEO, PRESENCE, locKey(id), "rider:" + id + ":orders"),
                id,
                Double.toString(p.lng()),
                // Redis GEO (EPSG:3857) rejects latitudes beyond +-85.05112878; a valid +-90 ping is clamped (BUG-006)
                Double.toString(Math.max(-GEO_MAX_LAT, Math.min(GEO_MAX_LAT, p.lat()))),
                Long.toString(clock.millis()),
                Long.toString(ts.toEpochMilli()),
                heading == null ? "" : heading.toString(),
                speed == null ? "" : speed.toString());
        if (r == null || r.isEmpty()) {
            throw new IllegalStateException("unexpected ping script result");
        }
        boolean applied = ((Number) r.get(0)).longValue() == 1L;
        List<UUID> orders = new ArrayList<>(r.size() - 1);
        for (int i = 1; i < r.size(); i++) {
            orders.add(UUID.fromString((String) r.get(i)));
        }
        return new PingResult(applied, orders);
    }

    @Override
    public List<NearbyRider> nearbyOnline(GeoPoint point, double radiusM, int limit) {
        if (limit <= 0 || radiusM <= 0) {
            return List.of();
        }
        // over-fetch: riders silent for 60 s but not yet swept are dropped by the presence filter
        GeoResults<GeoLocation<String>> found = redis.opsForGeo()
                .search(
                        GEO,
                        GeoReference.fromCoordinate(point.lng(), point.lat()),
                        new Distance(radiusM, DistanceUnit.METERS),
                        GeoSearchCommandArgs.newGeoSearchArgs()
                                .includeDistance()
                                .includeCoordinates()
                                .sortAscending()
                                // Over-fetch 4x: offline riders not yet swept (up to the
                                // 10 s sweep interval) are dropped by the presence filter below.
                                .limit(Math.min(limit * 4L, Integer.MAX_VALUE)));
        if (found == null || found.getContent().isEmpty()) {
            return List.of();
        }
        List<GeoResult<GeoLocation<String>>> content = found.getContent();
        Object[] members = content.stream().map(g -> g.getContent().getName()).toArray();
        List<Double> seen = redis.opsForZSet().score(PRESENCE, members);
        long now = clock.millis();
        List<NearbyRider> out = new ArrayList<>();
        for (int i = 0; i < content.size() && out.size() < limit; i++) {
            Double score = seen == null ? null : seen.get(i);
            if (score == null || !isOnline(score.longValue(), now)) {
                continue;
            }
            GeoResult<GeoLocation<String>> g = content.get(i);
            var coords = g.getContent().getPoint();
            out.add(new NearbyRider(
                    UUID.fromString(g.getContent().getName()),
                    new GeoPoint(coords.getY(), coords.getX()),
                    g.getDistance().getValue()));
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public Optional<RiderPosition> position(UUID riderId) {
        Map<Object, Object> h = redis.opsForHash().entries(locKey(riderId.toString()));
        if (h.isEmpty() || h.get("lat") == null) {
            return Optional.empty();
        }
        long seen = Long.parseLong((String) h.get("seen"));
        return Optional.of(new RiderPosition(
                riderId,
                new GeoPoint(Double.parseDouble((String) h.get("lat")), Double.parseDouble((String) h.get("lng"))),
                optDouble(h.get("heading")),
                optDouble(h.get("speed")),
                Instant.ofEpochMilli(Long.parseLong((String) h.get("ts"))),
                Instant.ofEpochMilli(seen),
                isOnline(seen, clock.millis())));
    }

    @Override
    public Set<UUID> online(Collection<UUID> riderIds) {
        if (riderIds.isEmpty()) {
            return Set.of();
        }
        List<UUID> ids = List.copyOf(riderIds);
        List<Double> seen = redis.opsForZSet()
                .score(PRESENCE, ids.stream().map(UUID::toString).toArray());
        long now = clock.millis();
        Set<UUID> online = new HashSet<>();
        for (int i = 0; seen != null && i < ids.size(); i++) {
            Double score = seen.get(i);
            if (score != null && isOnline(score.longValue(), now)) {
                online.add(ids.get(i));
            }
        }
        return online;
    }

    boolean isOnline(long lastSeenMs, long nowMs) {
        return nowMs - lastSeenMs < offlineAfter.toMillis();
    }

    /** Removes riders silent for at least the offline threshold; returns those actually removed. */
    @SuppressWarnings("unchecked")
    List<Swept> sweepStale() {
        long cutoff = clock.millis() - offlineAfter.toMillis();
        List<Swept> swept = new ArrayList<>();
        while (true) {
            Set<String> stale =
                    redis.opsForZSet().rangeByScore(PRESENCE, Double.NEGATIVE_INFINITY, cutoff, 0, SWEEP_BATCH);
            if (stale == null || stale.isEmpty()) {
                return swept;
            }
            Object[] args = new Object[stale.size() + 1];
            args[0] = Long.toString(cutoff);
            System.arraycopy(stale.toArray(), 0, args, 1, stale.size());
            List<String> removed = (List<String>) redis.execute(sweepScript, List.of(GEO, PRESENCE), args);
            if (removed == null || removed.isEmpty()) {
                // all candidates were refreshed by a ping in between; nothing left to remove now
                return swept;
            }
            for (int i = 0; i + 1 < removed.size(); i += 2) {
                swept.add(new Swept(UUID.fromString(removed.get(i)), Instant.ofEpochMilli((long)
                        Double.parseDouble(removed.get(i + 1)))));
            }
            if (stale.size() < SWEEP_BATCH) {
                return swept;
            }
        }
    }

    private static String locKey(String riderId) {
        return "rider:" + riderId + ":loc";
    }

    private static Double optDouble(Object v) {
        return v == null || ((String) v).isEmpty() ? null : Double.valueOf((String) v);
    }
}
