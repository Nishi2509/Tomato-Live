package com.tomatolive.dispatch.batching;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.dispatch.surge.SurgeLevel;
import com.tomatolive.shared.geo.GeoPoint;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BatchingPolicyTests {

    private static final GeoPoint RESTAURANT_A = new GeoPoint(12.9716, 77.5946);
    private static final GeoPoint DROP_A = new GeoPoint(12.9900, 77.6100);
    private final BatchingPolicy policy = new BatchingPolicy();

    /** {@code meters} north of a point (1 degree of latitude is about 111 km). */
    private static GeoPoint north(GeoPoint p, double meters) {
        return new GeoPoint(p.lat() + meters / 111_000.0, p.lng());
    }

    private static BatchOrder order(GeoPoint pickup, GeoPoint drop, boolean pickedUp) {
        return new BatchOrder(UUID.randomUUID(), pickup, drop, pickedUp);
    }

    @Test
    void nearbyPickupAndNearbyDropIsCompatible() {
        BatchOrder held = order(RESTAURANT_A, DROP_A, false);
        BatchOrder candidate = order(north(RESTAURANT_A, 300), north(DROP_A, 500), false);

        assertThat(policy.compatible(SurgeLevel.NORMAL, held, candidate, RESTAURANT_A))
                .isTrue();
    }

    @Test
    void farPickupIsIncompatible() {
        BatchOrder held = order(RESTAURANT_A, DROP_A, false);
        BatchOrder candidate = order(north(RESTAURANT_A, 5000), DROP_A, false);

        assertThat(policy.compatible(SurgeLevel.NORMAL, held, candidate, RESTAURANT_A))
                .isFalse();
    }

    @Test
    void farDropIsIncompatible() {
        BatchOrder held = order(RESTAURANT_A, DROP_A, false);
        BatchOrder candidate = order(RESTAURANT_A, north(DROP_A, 3000), false);

        assertThat(policy.compatible(SurgeLevel.NORMAL, held, candidate, RESTAURANT_A))
                .isFalse();
    }

    @Test
    void thresholdsLoosenWithTheSurgeLevel() {
        BatchOrder held = order(RESTAURANT_A, DROP_A, false);
        // pickup 1.2 km away (> 1.0 NORMAL, <= 1.5 BUSY), drop 2.5 km away (> 2.0 NORMAL, <= 3.0 BUSY)
        BatchOrder candidate = order(north(RESTAURANT_A, 1200), north(DROP_A, 2500), false);

        assertThat(policy.compatible(SurgeLevel.NORMAL, held, candidate, RESTAURANT_A))
                .isFalse();
        assertThat(policy.compatible(SurgeLevel.BUSY, held, candidate, RESTAURANT_A))
                .isTrue();
        assertThat(policy.compatible(SurgeLevel.SURGE, held, candidate, RESTAURANT_A))
                .isTrue();
    }

    @Test
    void afterPickupTheAnchorIsTheRiderNotTheRestaurant() {
        BatchOrder held = order(RESTAURANT_A, DROP_A, true);
        BatchOrder candidate = order(north(RESTAURANT_A, 300), north(DROP_A, 300), false);
        GeoPoint riderNearCandidate = north(RESTAURANT_A, 400);
        GeoPoint riderFarAway = north(RESTAURANT_A, 6000);

        assertThat(policy.compatible(SurgeLevel.NORMAL, held, candidate, riderNearCandidate))
                .isTrue();
        assertThat(policy.compatible(SurgeLevel.NORMAL, held, candidate, riderFarAway))
                .isFalse();
    }

    @Test
    void afterPickupWithoutARiderPositionIsIncompatible() {
        BatchOrder held = order(RESTAURANT_A, DROP_A, true);
        BatchOrder candidate = order(RESTAURANT_A, DROP_A, false);

        assertThat(policy.compatible(SurgeLevel.NORMAL, held, candidate, null)).isFalse();
    }
}
