package com.tomatolive.eval;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.random.RandomGenerator;

/** Uniform random points inside a disc around a centre. */
final class Placement {

    private static final double METERS_PER_DEG_LAT = 111_320.0;

    private Placement() {}

    /** sqrt(u) on the radius makes the distribution uniform over the disc's area, not its radius. */
    static GeoPoint randomWithin(GeoPoint centre, double radiusKm, RandomGenerator rnd) {
        double r = radiusKm * 1000.0 * Math.sqrt(rnd.nextDouble());
        double theta = 2 * Math.PI * rnd.nextDouble();
        double dLat = r * Math.sin(theta) / METERS_PER_DEG_LAT;
        double cos = Math.max(Math.cos(Math.toRadians(centre.lat())), 1e-6);
        double dLng = r * Math.cos(theta) / (METERS_PER_DEG_LAT * cos);
        double lat = Math.max(-90, Math.min(90, centre.lat() + dLat));
        double lng = centre.lng() + dLng;
        if (lng > 180) {
            lng -= 360;
        } else if (lng < -180) {
            lng += 360;
        }
        return new GeoPoint(lat, lng);
    }
}
