package com.tomatolive.support.delay;

import com.tomatolive.order.OrderEtaProvider;
import com.tomatolive.order.OrderQueries;
import com.tomatolive.order.OrderView;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.rider.RiderPosition;
import com.tomatolive.shared.geo.Haversine;
import com.tomatolive.support.delay.DelayFacts.Job;
import com.tomatolive.support.delay.DelayFacts.Offers;
import com.tomatolive.support.delay.DelayFacts.Rider;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Collects the {@link DelayFacts} of one order. The order, the rider position and the ETA come
 * through the public APIs of order and rider. Dispatch (offers, job) and the location samples have
 * no public read API yet, so they are read with narrow read-only SELECTs (see the T-017 notes).
 */
@Component
class DelayFactsAssembler {

    private final Clock clock;
    private final OrderQueries orders;
    private final RiderLocator riders;
    private final ObjectProvider<OrderEtaProvider> etaProvider;
    private final JdbcClient jdbc;

    DelayFactsAssembler(
            Clock clock,
            OrderQueries orders,
            RiderLocator riders,
            ObjectProvider<OrderEtaProvider> etaProvider,
            JdbcClient jdbc) {
        this.clock = clock;
        this.orders = orders;
        this.riders = riders;
        this.etaProvider = etaProvider;
        this.jdbc = jdbc;
    }

    Optional<DelayFacts> assemble(UUID orderId) {
        return orders.find(orderId).map(this::assemble);
    }

    DelayFacts assemble(OrderView o) {
        Instant now = clock.instant();
        if (o.status().isTerminal()) {
            return facts(o, now, null, Offers.none(), null, null);
        }
        OrderEtaProvider provider = etaProvider.getIfAvailable();
        Integer eta = provider == null ? null : provider.etaSeconds(o);
        return facts(o, now, eta, offers(o.id()), job(o.id()), rider(o, now));
    }

    private DelayFacts facts(OrderView o, Instant now, Integer eta, Offers offers, Job job, Rider rider) {
        return new DelayFacts(
                o.id(),
                now,
                o.status(),
                o.paymentStatus(),
                o.prepMinutes(),
                o.placedAt(),
                o.paidAt(),
                o.acceptedAt(),
                o.readyAt(),
                o.assignedAt(),
                o.promisedAt(),
                o.riderId(),
                eta,
                // The ETA at assignment time is not stored anywhere yet, so growth is unknown.
                null,
                offers,
                job,
                rider);
    }

    private Offers offers(UUID orderId) {
        return jdbc.sql("""
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE status = 'EXPIRED') AS expired,
                       max(created_at) AS last_offer_at,
                       (SELECT surge_level FROM offer WHERE order_id = :id ORDER BY created_at DESC, attempt_no DESC LIMIT 1) AS surge
                  FROM offer WHERE order_id = :id
                """)
                .param("id", orderId)
                .query((rs, n) -> new Offers(
                        rs.getInt("total"),
                        rs.getInt("expired"),
                        instant(rs.getTimestamp("last_offer_at")),
                        rs.getString("surge")))
                .single();
    }

    private Job job(UUID orderId) {
        return jdbc.sql("SELECT status, last_result, attempts FROM dispatch_job WHERE order_id = :id")
                .param("id", orderId)
                .query((rs, n) -> new Job(rs.getString("status"), rs.getString("last_result"), rs.getInt("attempts")))
                .optional()
                .orElse(null);
    }

    private Rider rider(OrderView o, Instant now) {
        if (o.riderId() == null) {
            return null;
        }
        Optional<RiderPosition> position = riders.position(o.riderId());
        boolean online = position.map(RiderPosition::online).orElse(false);
        Instant lastSeen = position.map(RiderPosition::lastSeen).orElse(null);

        record Sample(Instant at, double lat, double lng) {}
        List<Sample> samples = jdbc.sql("""
                SELECT at, lat, lng FROM rider_location_sample
                 WHERE rider_id = :rider AND at >= :since AND at <= :now ORDER BY at
                """)
                .param("rider", o.riderId())
                .param("since", Timestamp.from(now.minus(DelayClassifier.MOVEMENT_WINDOW)))
                .param("now", Timestamp.from(now))
                .query((rs, n) ->
                        new Sample(rs.getTimestamp("at").toInstant(), rs.getDouble("lat"), rs.getDouble("lng")))
                .list();
        long span = 0;
        double moved = 0;
        if (samples.size() >= 2) {
            Sample first = samples.get(0);
            span = samples.get(samples.size() - 1).at().getEpochSecond()
                    - first.at().getEpochSecond();
            for (Sample s : samples) {
                moved = Math.max(moved, Haversine.distanceMeters(first.lat(), first.lng(), s.lat(), s.lng()));
            }
        }
        return new Rider(o.riderId(), online, lastSeen, samples.size(), span, moved);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
