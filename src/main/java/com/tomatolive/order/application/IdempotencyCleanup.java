package com.tomatolive.order.application;

import com.tomatolive.order.infrastructure.IdempotencyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Hourly removal of expired idempotency keys (24 h TTL). */
@Component
class IdempotencyCleanup {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanup.class);

    private final IdempotencyRepository repository;

    IdempotencyCleanup(IdempotencyRepository repository) {
        this.repository = repository;
    }

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M")
    void purgeExpired() {
        int removed = purge();
        if (removed > 0) {
            log.info("removed {} expired idempotency keys", removed);
        }
    }

    int purge() {
        return repository.deleteExpired();
    }
}
