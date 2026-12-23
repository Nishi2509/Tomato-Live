package com.tomatolive.tracking.eta;

import java.time.Instant;
import java.util.List;

/**
 * ETA output. For CANCELLED, {@code etaSeconds} and {@code etaAt} are null.
 *
 * @param basis how the figure was derived
 */
public record EtaResult(Integer etaSeconds, Instant etaAt, Basis basis) {

    /**
     * @param legsM road-adjusted (haversine x 1.3) length of each leg, in metres, in travel order
     * @param stale true when the rider's last ping is older than 30 s and the previous ETA is being kept
     * @param surgeBufferS surge dispatch buffer included in the figure, in seconds
     */
    public record Basis(EtaStatus status, List<Long> legsM, boolean stale, int surgeBufferS) {}
}
