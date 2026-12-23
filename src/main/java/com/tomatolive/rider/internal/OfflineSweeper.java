package com.tomatolive.rider.internal;

import com.tomatolive.rider.RiderWentOffline;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Physical cleanup of silent riders (ADR-0009). Readers already treat stale presence as offline,
 * so the sweeper only keeps geo:riders small and emits {@link RiderWentOffline}.
 */
@Component
class OfflineSweeper {

    private static final Logger log = LoggerFactory.getLogger(OfflineSweeper.class);

    private final LocationStore store;
    private final ApplicationEventPublisher events;

    OfflineSweeper(LocationStore store, ApplicationEventPublisher events) {
        this.store = store;
        this.events = events;
    }

    @Scheduled(fixedDelayString = "${tomato.rider.sweep-interval:PT10S}")
    void scheduledSweep() {
        try {
            sweep();
        } catch (RuntimeException e) {
            log.warn("offline sweep failed, will retry", e);
        }
    }

    int sweep() {
        List<LocationStore.Swept> swept = store.sweepStale();
        for (LocationStore.Swept s : swept) {
            events.publishEvent(new RiderWentOffline(s.riderId(), s.lastSeen()));
        }
        if (!swept.isEmpty()) {
            log.info("{} riders went offline", swept.size());
        }
        return swept.size();
    }
}
