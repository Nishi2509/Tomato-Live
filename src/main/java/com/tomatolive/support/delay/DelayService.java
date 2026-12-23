package com.tomatolive.support.delay;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Entry point of the delay classifier for the rest of the support module (the admin endpoint now,
 * the AI tools in T-018): classify one order on demand, keep the current delays, read them back.
 */
@Service
public class DelayService {

    private static final Logger log = LoggerFactory.getLogger(DelayService.class);
    static final int SWEEP_LIMIT = 1000;
    public static final int MAX_PAGE = 500;

    private final DelayFactsAssembler assembler;
    private final DelayClassifier classifier;
    private final DelayStore store;
    private final Clock clock;
    private final TransactionTemplate tx;

    DelayService(
            DelayFactsAssembler assembler,
            DelayClassifier classifier,
            DelayStore store,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.tx = new TransactionTemplate(txManager);
        this.assembler = assembler;
        this.classifier = classifier;
        this.store = store;
        this.clock = clock;
    }

    /** Classifies the order now without storing anything; empty if the order does not exist. */
    @Transactional(readOnly = true)
    public Optional<DelayVerdict> classify(UUID orderId) {
        return assembler.assemble(orderId).map(classifier::classify);
    }

    /**
     * Classifies every active order. Late orders get their row upserted, orders that are on time
     * (or finished) lose theirs, so the table holds current delays only.
     *
     * @return the number of orders that are late now
     */
    public int sweep() {
        int late = 0;
        int failed = 0;
        for (UUID id : store.activeOrderIds(SWEEP_LIMIT)) {
            try {
                // One transaction per order: a failing order rolls back alone.
                Boolean isLate = tx.execute(status -> classifyAndStore(id));
                if (Boolean.TRUE.equals(isLate)) {
                    late++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("delay classification failed for order {}", id, e);
            }
        }
        int removed = store.removeFinished();
        log.debug("delay sweep: {} late, {} failed, {} finished rows removed", late, failed, removed);
        return late;
    }

    private boolean classifyAndStore(UUID orderId) {
        Optional<DelayVerdict> verdict = assembler.assemble(orderId).map(classifier::classify);
        if (verdict.isPresent() && verdict.get().late()) {
            store.upsert(orderId, verdict.get(), clock.instant());
            return true;
        }
        store.remove(orderId);
        return false;
    }

    /** What ops sees: the newest classification per order, and the order count per reason. */
    public record Report(List<StoredDelay> items, Map<DelayReason, Long> counts) {}

    @Transactional(readOnly = true)
    public Report report(DelayReason reason, Instant since, int limit) {
        return new Report(store.list(reason, since, limit), store.countsPerReason(reason, since));
    }
}
