package com.tomatolive.dispatch.surge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.geo.Geohash;
import org.junit.jupiter.api.Test;

class CellGeometryTests {

    @Test
    void centreOfACellIsInThatCell() {
        String cell = Geohash.cell(12.9716, 77.5946);
        CellGeometry.Circle c = CellGeometry.cover(cell);
        assertThat(Geohash.cell(c.center())).isEqualTo(cell);
    }

    @Test
    void radiusReachesEveryCornerOfTheCell() {
        String cell = Geohash.cell(12.9716, 77.5946);
        CellGeometry.Circle c = CellGeometry.cover(cell);
        // geohash-5 is about 4.9 km square, so the half-diagonal is about 3.5 km
        assertThat(c.radiusM()).isBetween(3000.0, 4000.0);
        GeoPoint centre = c.center();
        double dLat = 0.0219; // just under half of 0.0439 degrees
        double dLng = 0.0219;
        for (double sLat : new double[] {-1, 1}) {
            for (double sLng : new double[] {-1, 1}) {
                GeoPoint corner = new GeoPoint(centre.lat() + sLat * dLat, centre.lng() + sLng * dLng);
                assertThat(com.tomatolive.shared.geo.Haversine.distanceMeters(
                                centre.lat(), centre.lng(), corner.lat(), corner.lng()))
                        .isLessThan(c.radiusM());
            }
        }
    }

    @Test
    void rejectsNonGeohash() {
        assertThatThrownBy(() -> CellGeometry.cover("abcde!")).isInstanceOf(IllegalArgumentException.class);
    }
}
