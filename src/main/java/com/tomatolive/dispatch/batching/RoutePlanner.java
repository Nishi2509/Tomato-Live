package com.tomatolive.dispatch.batching;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * The stop order of a batched rider (ADR-0014): pickups first, nearest first, then drop-offs,
 * nearest first, each step measured from the previous stop. Pickups before drops keeps every
 * pickup ahead of its own drop. Pure, so it is unit-tested without any infrastructure.
 */
public final class RoutePlanner {

    public enum Kind {
        PICKUP,
        DROP
    }

    public record Stop(Kind kind, UUID orderId, GeoPoint point) {}

    private RoutePlanner() {}

    public static List<Stop> plan(GeoPoint riderPosition, List<BatchOrder> orders) {
        List<Stop> pickups = new ArrayList<>();
        List<Stop> drops = new ArrayList<>();
        for (BatchOrder o : orders) {
            if (!o.pickedUp()) {
                pickups.add(new Stop(Kind.PICKUP, o.orderId(), o.pickup()));
            }
            drops.add(new Stop(Kind.DROP, o.orderId(), o.drop()));
        }
        List<Stop> route = new ArrayList<>();
        GeoPoint from = riderPosition;
        from = chain(from, pickups, route);
        chain(from, drops, route);
        return route;
    }

    /** Appends {@code stops} to {@code out} nearest-neighbour first; returns where the last one is. */
    private static GeoPoint chain(GeoPoint from, List<Stop> stops, List<Stop> out) {
        List<Stop> left = new ArrayList<>(stops);
        GeoPoint at = from;
        while (!left.isEmpty()) {
            GeoPoint origin = at;
            Stop next = origin == null
                    ? left.stream().min(Comparator.comparing(Stop::orderId)).orElseThrow()
                    : left.stream()
                            .min(Comparator.comparingDouble(
                                            (Stop s) -> s.point().distanceMetersTo(origin))
                                    .thenComparing(Stop::orderId))
                            .orElseThrow();
            left.remove(next);
            out.add(next);
            at = next.point();
        }
        return at;
    }
}
