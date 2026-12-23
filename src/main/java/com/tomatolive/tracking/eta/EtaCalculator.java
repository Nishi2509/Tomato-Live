package com.tomatolive.tracking.eta;

import com.tomatolive.shared.geo.Haversine;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure ETA function implementing the status table in Architecture section 7. No Spring, no clock, no I/O.
 *
 * <p>Handover (1 min) is charged at every stop passed before this order's drop-off, so the pickup counts and an
 * earlier customer's drop-off counts, but the final drop-off does not.
 */
public final class EtaCalculator {

    public static final double ROAD_FACTOR = 1.3;
    public static final int HANDOVER_SECONDS = 60;
    public static final int APPROACH_ESTIMATE_SECONDS = 120;
    public static final Duration STALE_AFTER = Duration.ofSeconds(30);

    private final double speedMetersPerSecond;

    public EtaCalculator(double speedKmh) {
        if (!(speedKmh > 0)) {
            throw new IllegalArgumentException("speedKmh must be > 0");
        }
        this.speedMetersPerSecond = speedKmh / 3.6;
    }

    public EtaResult calculate(EtaInput in) {
        return switch (in.status()) {
            case CANCELLED -> new EtaResult(null, null, basis(in, List.of(), false));
            case DELIVERED -> result(in, 0, List.of(), false);
            case PLACED -> {
                List<Long> legs = List.of(roadMeters(in.pickup(), in.drop()));
                yield result(in, in.prepMinutes() * 60L + in.surgeBufferSeconds() + travel(legs), legs, false);
            }
            case ACCEPTED -> {
                long remainingPrep =
                        Math.max(0, Duration.between(in.now(), in.prepEnd()).getSeconds());
                List<Long> legs = List.of(roadMeters(in.pickup(), in.drop()));
                yield result(in, remainingPrep + in.surgeBufferSeconds() + travel(legs), legs, false);
            }
            case READY -> in.riderPosition() == null ? readyUnassigned(in) : fromRoute(in, true);
            case PICKED_UP -> fromRoute(in, false);
        };
    }

    private EtaResult readyUnassigned(EtaInput in) {
        List<Long> legs = List.of(roadMeters(in.pickup(), in.drop()));
        return result(in, in.surgeBufferSeconds() + APPROACH_ESTIMATE_SECONDS + travel(legs), legs, false);
    }

    private EtaResult fromRoute(EtaInput in, boolean beforePickup) {
        if (in.riderPosition() == null) {
            throw new IllegalArgumentException("riderPosition is required for status " + in.status());
        }
        List<EtaPoint> stops = in.routeStops().isEmpty()
                ? (beforePickup ? List.of(in.pickup(), in.drop()) : List.of(in.drop()))
                : in.routeStops();
        List<Long> legs = new ArrayList<>(stops.size());
        EtaPoint from = in.riderPosition();
        for (EtaPoint stop : stops) {
            legs.add(roadMeters(from, stop));
            from = stop;
        }
        long handovers = (long) (stops.size() - 1) * HANDOVER_SECONDS;
        boolean stale = in.riderLastPing() != null
                && Duration.between(in.riderLastPing(), in.now()).compareTo(STALE_AFTER) > 0;
        return result(in, travel(legs) + handovers, legs, stale);
    }

    private long travel(List<Long> legsM) {
        long meters = legsM.stream().mapToLong(Long::longValue).sum();
        return Math.round(meters / speedMetersPerSecond);
    }

    private static long roadMeters(EtaPoint a, EtaPoint b) {
        return Math.round(Haversine.distanceMeters(a.lat(), a.lng(), b.lat(), b.lng()) * ROAD_FACTOR);
    }

    private static EtaResult result(EtaInput in, long seconds, List<Long> legs, boolean stale) {
        int eta = (int) Math.min(Integer.MAX_VALUE, Math.max(0, seconds));
        return new EtaResult(eta, in.now().plusSeconds(eta), basis(in, legs, stale));
    }

    private static EtaResult.Basis basis(EtaInput in, List<Long> legs, boolean stale) {
        return new EtaResult.Basis(in.status(), List.copyOf(legs), stale, in.surgeBufferSeconds());
    }
}
