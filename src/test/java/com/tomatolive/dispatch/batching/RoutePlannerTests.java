package com.tomatolive.dispatch.batching;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.dispatch.batching.RoutePlanner.Kind;
import com.tomatolive.dispatch.batching.RoutePlanner.Stop;
import com.tomatolive.shared.geo.GeoPoint;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RoutePlannerTests {

    private static GeoPoint north(double meters) {
        return new GeoPoint(12.9716 + meters / 111_000.0, 77.5946);
    }

    @Test
    void pickupsFirstNearestFirstThenDropsNearestFirst() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        // A: pickup 100 m, drop 5000 m. B: pickup 400 m, drop 4000 m. The rider is at 0 m.
        BatchOrder orderA = new BatchOrder(a, north(100), north(5000), false);
        BatchOrder orderB = new BatchOrder(b, north(400), north(4000), false);

        List<Stop> route = RoutePlanner.plan(north(0), List.of(orderB, orderA));

        assertThat(route)
                .extracting(Stop::kind, Stop::orderId)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(Kind.PICKUP, a),
                        org.assertj.core.groups.Tuple.tuple(Kind.PICKUP, b),
                        org.assertj.core.groups.Tuple.tuple(Kind.DROP, b),
                        org.assertj.core.groups.Tuple.tuple(Kind.DROP, a));
    }

    @Test
    void anOrderAlreadyPickedUpHasNoPickupStop() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        BatchOrder orderA = new BatchOrder(a, north(100), north(1000), true);
        BatchOrder orderB = new BatchOrder(b, north(200), north(2000), false);

        List<Stop> route = RoutePlanner.plan(north(0), List.of(orderA, orderB));

        assertThat(route)
                .extracting(Stop::kind, Stop::orderId)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(Kind.PICKUP, b),
                        org.assertj.core.groups.Tuple.tuple(Kind.DROP, a),
                        org.assertj.core.groups.Tuple.tuple(Kind.DROP, b));
    }

    @Test
    void worksWithoutARiderPosition() {
        UUID a = UUID.randomUUID();
        BatchOrder orderA = new BatchOrder(a, north(100), north(1000), false);

        assertThat(RoutePlanner.plan(null, List.of(orderA))).hasSize(2);
    }
}
