package com.tomatolive.support.ask;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderView;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.support.delay.DelayReason;
import com.tomatolive.support.delay.DelayVerdict;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Builders for order facts with a fixed clock. */
final class Fixtures {

    static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    static final UUID CUSTOMER = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID RIDER = UUID.fromString("00000000-0000-0000-0000-0000000000b1");

    private Fixtures() {}

    static OrderView order(OrderStatus status, UUID customer, boolean riderAssigned) {
        return new OrderView(
                ORDER,
                customer,
                UUID.randomUUID(),
                riderAssigned ? RIDER : null,
                status,
                status == OrderStatus.PLACED ? "UNPAID" : "PAID",
                new BigDecimal("250.00"),
                "INR",
                new GeoPoint(12.97, 77.59),
                new GeoPoint(12.99, 77.61),
                "tdr1y",
                15,
                NOW.minusSeconds(25 * 60),
                NOW.minusSeconds(24 * 60),
                NOW.minusSeconds(22 * 60),
                NOW.minusSeconds(5 * 60),
                riderAssigned ? NOW.minusSeconds(3 * 60) : null,
                null,
                null,
                null,
                null,
                NOW.plusSeconds(10 * 60),
                List.of());
    }

    /** READY, no rider, ETA 10 min, not late. */
    static OrderFacts ready() {
        return facts(OrderStatus.READY, false, 600, DelayReason.NOT_LATE, null, Map.of(), null);
    }

    static OrderFacts facts(
            OrderStatus status,
            boolean riderAssigned,
            Integer etaSeconds,
            DelayReason primary,
            DelayReason secondary,
            Map<String, Object> evidence,
            Double distanceM) {
        return new OrderFacts(
                order(status, CUSTOMER, riderAssigned),
                NOW,
                etaSeconds,
                new DelayVerdict(primary, secondary, evidence),
                riderAssigned,
                riderAssigned ? Boolean.TRUE : null,
                riderAssigned ? NOW.minusSeconds(5) : null,
                distanceM);
    }
}
