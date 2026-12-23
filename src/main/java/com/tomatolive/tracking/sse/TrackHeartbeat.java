package com.tomatolive.tracking.sse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The 15 s heartbeat comment keeps proxies and load balancers from closing an idle stream. */
@Component
class TrackHeartbeat {

    private final TrackHub hub;
    private final TrackService tracking;
    private final int catchUpEvery;
    private long beats;

    TrackHeartbeat(
            TrackHub hub, TrackService tracking, @Value("${app.tracking.catch-up-every-beats:4}") int catchUpEvery) {
        this.hub = hub;
        this.tracking = tracking;
        this.catchUpEvery = Math.max(1, catchUpEvery);
    }

    /** Every beat a comment; every Nth beat (about a minute) also a catch-up against the database. */
    @Scheduled(fixedRateString = "${app.tracking.heartbeat-ms:15000}")
    void beat() {
        hub.heartbeat();
        if (++beats % catchUpEvery == 0) {
            tracking.reconcileWatched();
        }
    }
}
