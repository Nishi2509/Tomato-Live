package com.tomatolive.support.delay;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One persisted classification (a row of {@code delay_classification}). */
public record StoredDelay(
        long id,
        UUID orderId,
        DelayReason primary,
        DelayReason secondary,
        Map<String, Object> evidence,
        Instant firstDetectedAt,
        Instant classifiedAt) {}
