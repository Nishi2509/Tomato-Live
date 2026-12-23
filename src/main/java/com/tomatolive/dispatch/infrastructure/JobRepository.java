package com.tomatolive.dispatch.infrastructure;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.shared.geo.GeoPoint;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL on {@code dispatch_job}. Every time comparison uses the Postgres clock ({@code
 * clock_timestamp()}), so expiry and due-ness have exactly one clock (ADR-0008). Methods that
 * write must run inside the caller's transaction.
 */
@Repository
public class JobRepository {

    /** The job and the order columns the worker needs; both rows are locked by the claim. */
    public record ClaimedJob(
            UUID orderId,
            int attempts,
            OrderStatus orderStatus,
            UUID orderRiderId,
            GeoPoint pickup,
            String cell,
            double sinceReadyMs) {}

    private final JdbcClient jdbc;

    JobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Same transaction as the READY transition: no READY without a job, no job without READY. */
    public void insert(UUID orderId) {
        jdbc.sql("""
                INSERT INTO dispatch_job (order_id, status, run_at, attempts, created_at, updated_at)
                VALUES (:id, 'PENDING', clock_timestamp(), 0, clock_timestamp(), clock_timestamp())
                ON CONFLICT (order_id) DO NOTHING
                """).param("id", orderId).update();
    }

    /**
     * Claims one due job: locks the ORDER row with SKIP LOCKED (a row held by another worker, an
     * accept or a cancel is passed over, the worker never waits for an order), then locks that
     * order's job row.
     *
     * <p>Why two statements and not {@code FOR UPDATE OF j, o SKIP LOCKED}: with two tables
     * Postgres keeps the lock it already took on the first table when the second one turns out to
     * be locked and the candidate is skipped. A worker then held the job rows of orders it did not
     * claim and, waiting for a rider row, deadlocked with an accept that held that rider and wanted
     * that job row (seen in the T-012 mini-evaluator). Now the only job rows a worker ever holds
     * belong to orders whose row lock it also holds, and every other writer of a job row (accept,
     * decline, cancel) takes the order lock first, so nobody can wait for a job row while holding
     * something the worker needs. The one writer without the order lock, {@link #reschedule} after
     * a failure, holds nothing else.
     */
    public Optional<ClaimedJob> claimDue() {
        Optional<ClaimedJob> order = jdbc.sql("""
                SELECT j.order_id, j.attempts, o.status, o.rider_id, o.pickup_lat, o.pickup_lng, o.cell,
                       COALESCE(EXTRACT(EPOCH FROM (clock_timestamp() - o.ready_at)) * 1000, 0) AS since_ready_ms
                  FROM orders o JOIN dispatch_job j ON j.order_id = o.id
                 WHERE j.status = 'PENDING' AND j.run_at <= clock_timestamp()
                 ORDER BY o.ready_at, j.run_at
                 LIMIT 1
                   FOR UPDATE OF o SKIP LOCKED
                """)
                .query((rs, n) -> new ClaimedJob(
                        rs.getObject("order_id", UUID.class),
                        rs.getInt("attempts"),
                        OrderStatus.valueOf(rs.getString("status")),
                        rs.getObject("rider_id", UUID.class),
                        new GeoPoint(rs.getDouble("pickup_lat"), rs.getDouble("pickup_lng")),
                        rs.getString("cell"),
                        rs.getDouble("since_ready_ms")))
                .optional();
        if (order.isEmpty()) {
            return order;
        }
        // The first statement judged the job on its snapshot; under the order lock the job row is
        // locked and judged again (it may have been finished or rescheduled in between).
        Integer attempts = jdbc.sql("""
                SELECT attempts FROM dispatch_job
                 WHERE order_id = :id AND status = 'PENDING' AND run_at <= clock_timestamp()
                   FOR UPDATE
                """)
                .param("id", order.get().orderId())
                .query(Integer.class)
                .optional()
                .orElse(null);
        if (attempts == null) {
            return Optional.empty();
        }
        ClaimedJob c = order.get();
        return Optional.of(new ClaimedJob(
                c.orderId(), attempts, c.orderStatus(), c.orderRiderId(), c.pickup(), c.cell(), c.sinceReadyMs()));
    }

    public void markDone(UUID orderId, String result) {
        jdbc.sql("""
                UPDATE dispatch_job SET status = 'DONE', last_result = :result, updated_at = clock_timestamp()
                 WHERE order_id = :id AND status = 'PENDING'
                """).param("result", result).param("id", orderId).update();
    }

    /** An offer was made: the job is due again when it expires. Failures so far are forgotten. */
    public void scheduleAtOfferExpiry(UUID orderId, UUID offerId) {
        jdbc.sql("""
                UPDATE dispatch_job
                   SET run_at = (SELECT expires_at FROM offer WHERE id = :offer), attempts = 0,
                       last_result = 'OFFERED', updated_at = clock_timestamp()
                 WHERE order_id = :id
                """).param("offer", offerId).param("id", orderId).update();
    }

    /** Woken early (spurious wake): wait for the pending offer's expiry again; nothing else changes. */
    public void rescheduleAtOfferExpiry(UUID orderId, UUID offerId) {
        jdbc.sql("""
                UPDATE dispatch_job
                   SET run_at = (SELECT expires_at FROM offer WHERE id = :offer), updated_at = clock_timestamp()
                 WHERE order_id = :id
                """).param("offer", offerId).param("id", orderId).update();
    }

    /** Due now (used when something freed the order up, for example a late accept that expired the offer). */
    public void runNow(UUID orderId) {
        jdbc.sql("""
                UPDATE dispatch_job SET run_at = clock_timestamp(), updated_at = clock_timestamp()
                 WHERE order_id = :id AND status = 'PENDING'
                """).param("id", orderId).update();
    }

    /**
     * Backoff 1, 2, 4, 8 and then 10 seconds, counted in {@code attempts} (reset by a successful
     * offer). Used for "no candidates" and for failures. Guarded on PENDING; touches only the job row.
     */
    public void reschedule(UUID orderId, String result) {
        jdbc.sql("""
                UPDATE dispatch_job
                   SET run_at = clock_timestamp() + make_interval(secs => LEAST(10, POWER(2, LEAST(attempts, 4)))),
                       attempts = attempts + 1, last_result = :result, updated_at = clock_timestamp()
                 WHERE order_id = :id AND status = 'PENDING'
                """).param("result", result).param("id", orderId).update();
    }

    public long countPending() {
        return jdbc.sql("SELECT count(*) FROM dispatch_job WHERE status = 'PENDING'")
                .query(Long.class)
                .single();
    }

    public long countDue() {
        return jdbc.sql("SELECT count(*) FROM dispatch_job WHERE status = 'PENDING' AND run_at <= clock_timestamp()")
                .query(Long.class)
                .single();
    }
}
