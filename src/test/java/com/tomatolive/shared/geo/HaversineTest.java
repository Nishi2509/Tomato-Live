package com.tomatolive.shared.geo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class HaversineTest {

    @Test
    void oneDegreeOfLatitudeIsAbout111Kilometres() {
        assertThat(Haversine.distanceMeters(0, 0, 1, 0)).isCloseTo(111_195, within(100.0));
        // the same on another meridian and in the southern hemisphere: latitude arcs do not depend on them
        assertThat(Haversine.distanceMeters(-30, 77, -29, 77)).isCloseTo(111_195, within(100.0));
    }

    @Test
    void longitudeDegreesShrinkWithLatitude() {
        double equator = Haversine.distanceMeters(0, 10, 0, 11);
        double at60 = Haversine.distanceMeters(60, 10, 60, 11);
        assertThat(equator).isCloseTo(111_195, within(100.0));
        assertThat(at60 / equator).isCloseTo(0.5, within(0.01));
    }

    @Test
    void isSymmetricAndZeroForTheSamePoint() {
        assertThat(Haversine.distanceMeters(12.97, 77.59, 12.97, 77.59)).isZero();
        assertThat(Haversine.distanceMeters(12.97, 77.59, 13.08, 80.27))
                .isEqualTo(Haversine.distanceMeters(13.08, 80.27, 12.97, 77.59));
    }
}
