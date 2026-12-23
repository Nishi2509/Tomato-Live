package com.tomatolive.shared.geo;

/** Standard base-32 geohash encoding. Pure and thread-safe. */
public final class Geohash {

    /** Precision used for demand/surge cells (about 4.9 km by 4.9 km). */
    public static final int CELL_PRECISION = 5;

    private static final char[] BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz".toCharArray();

    private Geohash() {}

    public static String cell(double lat, double lng) {
        return encode(lat, lng, CELL_PRECISION);
    }

    public static String cell(GeoPoint p) {
        return encode(p.lat(), p.lng(), CELL_PRECISION);
    }

    public static String encode(double lat, double lng, int precision) {
        if (precision < 1 || precision > 12) {
            throw new IllegalArgumentException("precision must be 1..12");
        }
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw new IllegalArgumentException("coordinate out of range: " + lat + "," + lng);
        }
        double latMin = -90, latMax = 90, lngMin = -180, lngMax = 180;
        StringBuilder out = new StringBuilder(precision);
        boolean evenBit = true; // even bits encode longitude
        int bit = 0;
        int idx = 0;
        while (out.length() < precision) {
            if (evenBit) {
                double mid = (lngMin + lngMax) / 2;
                if (lng >= mid) {
                    idx = (idx << 1) | 1;
                    lngMin = mid;
                } else {
                    idx <<= 1;
                    lngMax = mid;
                }
            } else {
                double mid = (latMin + latMax) / 2;
                if (lat >= mid) {
                    idx = (idx << 1) | 1;
                    latMin = mid;
                } else {
                    idx <<= 1;
                    latMax = mid;
                }
            }
            evenBit = !evenBit;
            if (++bit == 5) {
                out.append(BASE32[idx]);
                bit = 0;
                idx = 0;
            }
        }
        return out.toString();
    }
}
