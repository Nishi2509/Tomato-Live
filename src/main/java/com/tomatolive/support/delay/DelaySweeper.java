package com.tomatolive.support.delay;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every 60 s: persist the classification of the late active orders. */
@Component
@ConditionalOnProperty(name = "app.support.delay-sweep-enabled", havingValue = "true", matchIfMissing = true)
class DelaySweeper {

    private final DelayService service;

    DelaySweeper(DelayService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "PT60S", initialDelayString = "PT60S")
    void run() {
        service.sweep();
    }
}
