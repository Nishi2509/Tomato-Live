package com.tomatolive.tracking.state;

import com.tomatolive.order.OrderQueries;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderView;
import com.tomatolive.tracking.eta.EtaPoint;
import com.tomatolive.tracking.eta.EtaResult;
import com.tomatolive.tracking.eta.EtaStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * The track cache: Redis hash {@code order:{id}:track}, written by tracking's own listeners and read
 * through from Postgres on a miss (Architecture section 7). Redis trouble never fails a caller: the
 * database is the source of truth, so a cache read that fails is treated as a miss.
 */
@Component
public class TrackStateStore {

    private static final Logger log = LoggerFactory.getLogger(TrackStateStore.class);
    private static final Duration TTL = Duration.ofHours(6);
    /** An ETA older than this is no baseline for smoothing: the rider may have moved a long way since. */
    static final Duration BASELINE_MAX_AGE = Duration.ofSeconds(60);

    private final StringRedisTemplate redis;
    private final OrderQueries orders;
    private final Clock clock;

    TrackStateStore(StringRedisTemplate redis, OrderQueries orders, Clock clock) {
        this.clock = clock;
        this.redis = redis;
        this.orders = orders;
    }

    public static String key(UUID orderId) {
        return "order:" + orderId + ":track";
    }

    /** The cached state, or on a miss the state read from the database (which is then cached). */
    public Optional<TrackState> get(UUID orderId) {
        Optional<TrackState> cached = readCache(orderId);
        return cached.isPresent() ? cached : refresh(orderId);
    }

    /**
     * Re-reads the order from the database and rewrites the cached fields, keeping the stored ETA. A plain read:
     * it must run on a thread that holds no database connection (never inside an after-commit callback of a
     * request), or two connections per thread can exhaust the pool.
     */
    public Optional<TrackState> refresh(UUID orderId) {
        Optional<OrderView> view = orders.find(orderId);
        if (view.isEmpty()) {
            return Optional.empty();
        }
        TrackState state = TrackState.from(view.get(), readEta(orderId));
        write(state);
        return Optional.of(state);
    }

    public void saveEta(UUID orderId, EtaResult eta) {
        try {
            String key = key(orderId);
            if (eta == null || eta.etaSeconds() == null) {
                redis.opsForHash()
                        .delete(
                                key,
                                "eta_s",
                                "eta_at",
                                "eta_status",
                                "eta_stale",
                                "eta_surge",
                                "eta_legs",
                                "eta_calc_at");
                return;
            }
            Map<String, String> f = new HashMap<>();
            f.put("eta_s", Integer.toString(eta.etaSeconds()));
            f.put("eta_at", Long.toString(eta.etaAt().toEpochMilli()));
            f.put("eta_calc_at", Long.toString(clock.millis()));
            f.put("eta_status", eta.basis().status().name());
            f.put("eta_stale", Boolean.toString(eta.basis().stale()));
            f.put("eta_surge", Integer.toString(eta.basis().surgeBufferS()));
            f.put(
                    "eta_legs",
                    String.join(
                            ",",
                            eta.basis().legsM().stream().map(String::valueOf).toList()));
            redis.opsForHash().putAll(key, f);
            redis.expire(key, TTL);
        } catch (DataAccessException e) {
            log.warn("could not cache the ETA of order {}", orderId, e);
        }
    }

    /** Records the first ETA computed after assignment; later calls do not overwrite it. */
    public void saveEtaAtAssignment(UUID orderId, int seconds) {
        try {
            redis.opsForHash().putIfAbsent(key(orderId), "eta_at_assignment_s", Integer.toString(seconds));
            redis.expire(key(orderId), TTL);
        } catch (DataAccessException e) {
            log.warn("could not record the assignment ETA of order {}", orderId, e);
        }
    }

    public Optional<Integer> etaAtAssignment(UUID orderId) {
        try {
            Object v = redis.opsForHash().get(key(orderId), "eta_at_assignment_s");
            return v == null ? Optional.empty() : Optional.of(Integer.parseInt((String) v));
        } catch (DataAccessException | NumberFormatException e) {
            log.warn("could not read the assignment ETA of order {}", orderId, e);
            return Optional.empty();
        }
    }

    /** Forgets the cached state of an order (an event for it was lost, so the cache may be behind). */
    public void evict(UUID orderId) {
        try {
            redis.delete(key(orderId));
        } catch (DataAccessException e) {
            log.warn("could not evict the track cache of order {}", orderId, e);
        }
    }

    public Optional<EtaResult> lastEta(UUID orderId) {
        return Optional.ofNullable(readEta(orderId));
    }

    private Optional<TrackState> readCache(UUID orderId) {
        try {
            Map<Object, Object> raw = redis.opsForHash().entries(key(orderId));
            if (raw.isEmpty() || !raw.containsKey("status") || !raw.containsKey("pickup_lat")) {
                return Optional.empty();
            }
            Map<String, String> f = new HashMap<>();
            raw.forEach((k, v) -> f.put((String) k, (String) v));
            return Optional.of(parse(orderId, f));
        } catch (DataAccessException | IllegalArgumentException | NullPointerException e) {
            log.warn("track cache read failed for order {}, using the database", orderId, e);
            return Optional.empty();
        }
    }

    private TrackState parse(UUID orderId, Map<String, String> f) {
        return new TrackState(
                orderId,
                OrderStatus.valueOf(f.get("status")),
                f.get("payment_status"),
                uuid(f.get("customer_id")),
                uuid(f.get("rider_id")),
                new EtaPoint(Double.parseDouble(f.get("pickup_lat")), Double.parseDouble(f.get("pickup_lng"))),
                new EtaPoint(Double.parseDouble(f.get("drop_lat")), Double.parseDouble(f.get("drop_lng"))),
                Integer.parseInt(f.get("prep_minutes")),
                instant(f.get("prep_end")),
                instant(f.get("promised_at")),
                freshEta(f));
    }

    private EtaResult readEta(UUID orderId) {
        try {
            List<Object> values = redis.opsForHash()
                    .multiGet(
                            key(orderId),
                            List.of(
                                    "eta_s",
                                    "eta_at",
                                    "eta_status",
                                    "eta_stale",
                                    "eta_surge",
                                    "eta_legs",
                                    "eta_calc_at"));
            if (values.get(0) == null) {
                return null;
            }
            Map<String, String> f = new HashMap<>();
            String[] names = {"eta_s", "eta_at", "eta_status", "eta_stale", "eta_surge", "eta_legs", "eta_calc_at"};
            for (int i = 0; i < names.length; i++) {
                f.put(names[i], (String) values.get(i));
            }
            return freshEta(f);
        } catch (DataAccessException | IllegalArgumentException | NullPointerException e) {
            log.warn("could not read the cached ETA of order {}", orderId, e);
            return null;
        }
    }

    private EtaResult freshEta(Map<String, String> f) {
        EtaResult eta = eta(f);
        String calc = f.get("eta_calc_at");
        if (eta == null || calc == null || calc.isEmpty()) {
            return null;
        }
        boolean old = clock.millis() - Long.parseLong(calc) > BASELINE_MAX_AGE.toMillis();
        return old ? null : eta;
    }

    private static EtaResult eta(Map<String, String> f) {
        if (f.get("eta_s") == null || f.get("eta_at") == null || f.get("eta_status") == null) {
            return null;
        }
        List<Long> legs = new ArrayList<>();
        String raw = f.get("eta_legs");
        if (raw != null && !raw.isEmpty()) {
            for (String leg : raw.split(",")) {
                legs.add(Long.parseLong(leg));
            }
        }
        return new EtaResult(
                Integer.parseInt(f.get("eta_s")),
                instant(f.get("eta_at")),
                new EtaResult.Basis(
                        EtaStatus.valueOf(f.get("eta_status")),
                        legs,
                        Boolean.parseBoolean(f.get("eta_stale")),
                        f.get("eta_surge") == null ? 0 : Integer.parseInt(f.get("eta_surge"))));
    }

    private void write(TrackState s) {
        try {
            String key = key(s.orderId());
            Map<String, String> f = new HashMap<>();
            f.put("status", s.status().name());
            f.put("payment_status", s.paymentStatus() == null ? "" : s.paymentStatus());
            f.put("customer_id", s.customerId().toString());
            f.put("pickup_lat", Double.toString(s.pickup().lat()));
            f.put("pickup_lng", Double.toString(s.pickup().lng()));
            f.put("drop_lat", Double.toString(s.drop().lat()));
            f.put("drop_lng", Double.toString(s.drop().lng()));
            f.put("prep_minutes", Integer.toString(s.prepMinutes()));
            redis.opsForHash().putAll(key, f);
            optional(key, "rider_id", s.riderId() == null ? null : s.riderId().toString());
            optional(
                    key,
                    "prep_end",
                    s.prepEnd() == null ? null : Long.toString(s.prepEnd().toEpochMilli()));
            optional(
                    key,
                    "promised_at",
                    s.promisedAt() == null ? null : Long.toString(s.promisedAt().toEpochMilli()));
            redis.expire(key, TTL);
        } catch (DataAccessException e) {
            log.warn("could not cache the track state of order {}", s.orderId(), e);
        }
    }

    private void optional(String key, String field, String value) {
        if (value == null) {
            redis.opsForHash().delete(key, field);
        } else {
            redis.opsForHash().put(key, field, value);
        }
    }

    private static UUID uuid(String s) {
        return s == null || s.isEmpty() ? null : UUID.fromString(s);
    }

    private static Instant instant(String epochMillis) {
        return epochMillis == null || epochMillis.isEmpty() ? null : Instant.ofEpochMilli(Long.parseLong(epochMillis));
    }
}
