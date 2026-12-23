package com.tomatolive.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PlacementTest {

    private static final GeoPoint CENTRE = new GeoPoint(12.9716, 77.5946);

    @Test
    void pointsStayInsideTheDiscAndCoverIt() {
        Random rnd = new Random(42);
        int inner = 0;
        int n = 4000;
        for (int i = 0; i < n; i++) {
            GeoPoint p = Placement.randomWithin(CENTRE, 1.5, rnd);
            double d = CENTRE.distanceMetersTo(p);
            assertThat(d).isLessThanOrEqualTo(1500 * 1.005);
            if (d < 750) {
                inner++;
            }
        }
        // Uniform over area: half the radius holds a quarter of the points (not half).
        assertThat(inner / (double) n).isBetween(0.22, 0.28);
    }

    @Test
    void sameSeedGivesSamePoints() {
        assertThat(Placement.randomWithin(CENTRE, 1.5, new Random(7)))
                .isEqualTo(Placement.randomWithin(CENTRE, 1.5, new Random(7)));
    }

    @Test
    void staysInValidRangeNearTheDateLineAndPoles() {
        Random rnd = new Random(1);
        for (int i = 0; i < 200; i++) {
            Placement.randomWithin(new GeoPoint(89.99, 179.999), 5, rnd);
            Placement.randomWithin(new GeoPoint(0, -179.999), 5, rnd);
        }
    }
}
