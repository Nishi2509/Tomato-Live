package com.tomatolive.tracking.eta;

/** A WGS84 coordinate used by the ETA engine. */
public record EtaPoint(double lat, double lng) {

    public EtaPoint {
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180 || Double.isNaN(lat) || Double.isNaN(lng)) {
            throw new IllegalArgumentException("invalid coordinate: " + lat + "," + lng);
        }
    }
}
