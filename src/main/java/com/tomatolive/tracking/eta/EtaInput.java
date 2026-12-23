package com.tomatolive.tracking.eta;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Everything the calculator needs; the caller (tracking's EtaService adapter) assembles it from live data.
 *
 * @param status order status
 * @param now evaluation time (injected, never read from a clock here)
 * @param prepMinutes restaurant prep time, used while PLACED
 * @param prepEnd accepted_at + prep, used while ACCEPTED
 * @param pickup restaurant location
 * @param drop customer location
 * @param riderPosition last known rider position; null when no rider is assigned
 * @param riderLastPing time of the rider's last ping; null when unknown
 * @param routeStops ordered stops from the rider's position, ending with THIS order's drop-off (batching); empty means
 *     the single-order default (pickup then drop when READY, drop only when PICKED_UP)
 * @param surgeBufferSeconds dispatch buffer for the current surge level
 */
public record EtaInput(
        EtaStatus status,
        Instant now,
        int prepMinutes,
        Instant prepEnd,
        EtaPoint pickup,
        EtaPoint drop,
        EtaPoint riderPosition,
        Instant riderLastPing,
        List<EtaPoint> routeStops,
        int surgeBufferSeconds) {

    public EtaInput {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(now, "now");
        if (prepMinutes < 0 || surgeBufferSeconds < 0) {
            throw new IllegalArgumentException("prepMinutes and surgeBufferSeconds must be >= 0");
        }
        routeStops = routeStops == null ? List.of() : List.copyOf(routeStops);
        // fail here with a clear message instead of an NPE deep inside the calculator
        switch (status) {
            case PLACED, READY -> {
                Objects.requireNonNull(pickup, "pickup is required for " + status);
                Objects.requireNonNull(drop, "drop is required for " + status);
            }
            case ACCEPTED -> {
                Objects.requireNonNull(pickup, "pickup is required for " + status);
                Objects.requireNonNull(drop, "drop is required for " + status);
                Objects.requireNonNull(prepEnd, "prepEnd is required for " + status);
            }
            case PICKED_UP -> Objects.requireNonNull(drop, "drop is required for " + status);
            case DELIVERED, CANCELLED -> {
                // no geometry needed
            }
        }
    }
}
