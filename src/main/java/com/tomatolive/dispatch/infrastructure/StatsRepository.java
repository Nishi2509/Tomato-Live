package com.tomatolive.dispatch.infrastructure;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Straight SQL invariant checks and latency percentiles for the admin stats endpoint. */
@Repository
public class StatsRepository {

    /** The percentiles are over orders that turned READY in the last 24 hours; null when there is no data. */
    public record Percentiles(Long p50Ms, Long p95Ms) {}

    private final JdbcClient jdbc;

    StatsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Orders with more than one ACTIVE-or-COMPLETED assignment, or whose assignment rider differs
     * from {@code orders.rider_id}. Must be 0 (ADR-0008 backs it with ux_assignment_active).
     */
    public long doubleAssignments() {
        return jdbc.sql("""
                SELECT count(*) FROM (
                    SELECT order_id FROM assignment
                     WHERE status IN ('ACTIVE', 'COMPLETED')
                     GROUP BY order_id HAVING count(*) > 1
                    UNION
                    SELECT a.order_id FROM assignment a JOIN orders o ON o.id = a.order_id
                     WHERE a.status IN ('ACTIVE', 'COMPLETED') AND o.rider_id IS DISTINCT FROM a.rider_id
                ) bad
                """).query(Long.class).single();
    }

    /**
     * Riders whose load plus open offers exceed capacity, or whose active_load differs from their
     * ACTIVE assignments. Must be 0 (ck_rider_capacity makes the first impossible).
     */
    public long ridersOverCapacity() {
        return jdbc.sql("""
                SELECT count(*) FROM rider r
                 WHERE r.active_load + r.pending_offers > r.capacity
                    OR r.active_load <> (SELECT count(*) FROM assignment a
                                          WHERE a.rider_id = r.id AND a.status = 'ACTIVE')
                """).query(Long.class).single();
    }

    /** READY to the first offer, per order. */
    public Percentiles timeToOffer() {
        return percentiles("""
                SELECT EXTRACT(EPOCH FROM (min(f.created_at) - o.ready_at)) * 1000 AS ms
                  FROM offer f JOIN orders o ON o.id = f.order_id
                 WHERE o.ready_at > clock_timestamp() - interval '24 hours'
                 GROUP BY o.id, o.ready_at
                """);
    }

    /** READY to the (first still valid) assignment, per order. */
    public Percentiles timeToAssign() {
        return percentiles("""
                SELECT EXTRACT(EPOCH FROM (min(a.assigned_at) - o.ready_at)) * 1000 AS ms
                  FROM assignment a JOIN orders o ON o.id = a.order_id
                 WHERE a.status IN ('ACTIVE', 'COMPLETED') AND o.ready_at > clock_timestamp() - interval '24 hours'
                 GROUP BY o.id, o.ready_at
                """);
    }

    private Percentiles percentiles(String perOrderSql) {
        return jdbc.sql("SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY ms) AS p50,"
                        + " percentile_cont(0.95) WITHIN GROUP (ORDER BY ms) AS p95 FROM (" + perOrderSql + ") t")
                .query((rs, n) -> new Percentiles(round(rs.getObject("p50")), round(rs.getObject("p95"))))
                .single();
    }

    private static Long round(Object value) {
        return value == null ? null : Math.round(((Number) value).doubleValue());
    }
}
