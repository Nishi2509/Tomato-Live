package com.tomatolive.tracking.state;

import com.tomatolive.tracking.eta.EtaPoint;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads a batched rider's stop order from {@code rider:{id}:route} (written by dispatch after an
 * accept; format {@code P|D,orderId,lat,lng} joined by ';'). Gives the stops from the rider to THIS
 * order's drop-off, which is what the ETA calculator's {@code routeStops} wants. A route that is
 * missing, unreadable or does not mention the order is "stale": the result is empty and the caller
 * uses the direct ETA.
 *
 * <p>The route is rewritten on accept, delivery and cancel, not on pickup. After the first pickup the
 * stored route still holds that pickup stop, which can only lengthen the walk, so a batched ETA may
 * over-estimate until the next rewrite; it never under-estimates.
 */
@Component
class RouteReader {

    private static final Logger log = LoggerFactory.getLogger(RouteReader.class);

    private final StringRedisTemplate redis;

    RouteReader(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Never throws. Empty means "no usable route": use the direct ETA. */
    List<EtaPoint> stopsTo(UUID riderId, UUID orderId, boolean pickedUp) {
        try {
            String raw = redis.opsForValue().get("rider:" + riderId + ":route");
            return raw == null || raw.isBlank() ? List.of() : parse(raw, orderId, pickedUp);
        } catch (RuntimeException e) {
            log.warn("route of rider {} unreadable, using the direct ETA", riderId, e);
            return List.of();
        }
    }

    static List<EtaPoint> parse(String raw, UUID orderId, boolean pickedUp) {
        String id = orderId.toString();
        List<EtaPoint> stops = new ArrayList<>();
        boolean sawOwnPickup = false;
        for (String entry : raw.split(";")) {
            String[] f = entry.split(",");
            if (f.length != 4) {
                return List.of();
            }
            boolean own = f[1].equals(id);
            boolean pickup = f[0].equals("P");
            if (own && pickup) {
                sawOwnPickup = true;
                if (pickedUp) {
                    continue; // already behind the rider
                }
            }
            stops.add(new EtaPoint(Double.parseDouble(f[2]), Double.parseDouble(f[3])));
            if (own && !pickup) {
                // the order not yet picked up must have been on the route before its drop, else it is stale
                return pickedUp || sawOwnPickup ? List.copyOf(stops) : List.of();
            }
        }
        return List.of(); // this order's drop is not on the route
    }
}
