package com.tomatolive.dispatch.surge;

import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.geo.Haversine;

/** Centre and covering radius of a geohash cell, to find the riders inside it with one GEO search. */
final class CellGeometry {

    private static final String BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz";

    /** Centre of the cell and a radius (metres) that reaches every corner. */
    record Circle(GeoPoint center, double radiusM) {}

    private CellGeometry() {}

    static Circle cover(String geohash) {
        double latMin = -90, latMax = 90, lngMin = -180, lngMax = 180;
        boolean evenBit = true;
        for (char c : geohash.toCharArray()) {
            int idx = BASE32.indexOf(c);
            if (idx < 0) {
                throw new IllegalArgumentException("not a geohash: " + geohash);
            }
            for (int bit = 4; bit >= 0; bit--) {
                boolean on = ((idx >> bit) & 1) == 1;
                if (evenBit) {
                    double mid = (lngMin + lngMax) / 2;
                    if (on) {
                        lngMin = mid;
                    } else {
                        lngMax = mid;
                    }
                } else {
                    double mid = (latMin + latMax) / 2;
                    if (on) {
                        latMin = mid;
                    } else {
                        latMax = mid;
                    }
                }
                evenBit = !evenBit;
            }
        }
        GeoPoint center = new GeoPoint((latMin + latMax) / 2, (lngMin + lngMax) / 2);
        // the far corner is the widest one; 1% slack for the spherical approximation
        double radius = Haversine.distanceMeters(center.lat(), center.lng(), latMax, lngMax) * 1.01;
        return new Circle(center, radius);
    }
}
