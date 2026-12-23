package com.tomatolive.dispatch.batching;

import com.tomatolive.dispatch.batching.RoutePlanner.Stop;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis key {@code rider:{id}:route}: one string, so a reader never sees a half-written route.
 * Format: stops separated by ';', each {@code P|D,orderId,lat,lng}. Tracking's RouteReader parses
 * the same format. The TTL bounds the damage of a missed clean-up.
 */
@Component
class RouteStore {

    static final Duration TTL = Duration.ofHours(2);

    private final StringRedisTemplate redis;

    RouteStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void write(UUID riderId, List<Stop> route) {
        String value = route.stream()
                .map(s -> (s.kind() == RoutePlanner.Kind.PICKUP ? "P" : "D") + "," + s.orderId() + ","
                        + s.point().lat() + "," + s.point().lng())
                .collect(Collectors.joining(";"));
        redis.opsForValue().set(key(riderId), value, TTL);
    }

    void clear(UUID riderId) {
        redis.delete(key(riderId));
    }

    static String key(UUID riderId) {
        return "rider:" + riderId + ":route";
    }
}
