package com.tomatolive.shared.geo;

/** A WGS84 coordinate in degrees. */
public record GeoPoint(double lat, double lng) {

    public GeoPoint {
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180 || Double.isNaN(lat) || Double.isNaN(lng)) {
            throw new IllegalArgumentException("coordinate out of range: " + lat + "," + lng);
        }
    }

    public double distanceMetersTo(GeoPoint other) {
        return Haversine.distanceMeters(lat, lng, other.lat, other.lng);
    }
}
