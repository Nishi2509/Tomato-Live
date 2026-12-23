package com.tomatolive.support.ask;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Narrow read-only SELECTs for what order, rider and dispatch expose no public read API for yet
 * (same approach as the delay facts assembler). Rider ids are never selected: a customer never
 * sees who else was offered the order.
 */
@Component
class AskReads {

    record ActiveOrder(UUID id, String status, Instant placedAt) {}

    record OfferRow(int attempt, String status, Instant createdAt, Instant expiresAt) {}

    record AssignmentRow(String status, Instant assignedAt) {}

    record JobRow(String status, String lastResult, int attempts) {}

    record DispatchHistory(List<OfferRow> offers, AssignmentRow assignment, JobRow job) {}

    static final int MAX_ORDERS = 10;
    static final int MAX_OFFERS = 20;

    private final JdbcClient jdbc;

    AskReads(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The customer's unfinished orders, newest first. */
    List<ActiveOrder> activeOrders(UUID customerId) {
        return jdbc.sql("""
                SELECT id, status, placed_at FROM orders
                 WHERE customer_id = :c AND status NOT IN ('DELIVERED', 'CANCELLED')
                 ORDER BY placed_at DESC LIMIT :n
                """)
                .param("c", customerId)
                .param("n", MAX_ORDERS)
                .query((rs, i) -> new ActiveOrder(
                        rs.getObject("id", UUID.class), rs.getString("status"), instant(rs, "placed_at")))
                .list();
    }

    /** The customer's newest order of any status. */
    Optional<UUID> latestOrderId(UUID customerId) {
        return jdbc.sql("SELECT id FROM orders WHERE customer_id = :c ORDER BY placed_at DESC LIMIT 1")
                .param("c", customerId)
                .query(UUID.class)
                .optional();
    }

    DispatchHistory dispatchHistory(UUID orderId) {
        List<OfferRow> offers = jdbc.sql("""
                SELECT attempt_no, status, created_at, expires_at FROM offer
                 WHERE order_id = :id ORDER BY created_at, attempt_no LIMIT :n
                """)
                .param("id", orderId)
                .param("n", MAX_OFFERS)
                .query((rs, i) -> new OfferRow(
                        rs.getInt("attempt_no"),
                        rs.getString("status"),
                        instant(rs, "created_at"),
                        instant(rs, "expires_at")))
                .list();
        AssignmentRow assignment = jdbc.sql("""
                SELECT status, assigned_at FROM assignment
                 WHERE order_id = :id ORDER BY assigned_at DESC LIMIT 1
                """)
                .param("id", orderId)
                .query((rs, i) -> new AssignmentRow(rs.getString("status"), instant(rs, "assigned_at")))
                .optional()
                .orElse(null);
        JobRow job = jdbc.sql("SELECT status, last_result, attempts FROM dispatch_job WHERE order_id = :id")
                .param("id", orderId)
                .query((rs, i) ->
                        new JobRow(rs.getString("status"), rs.getString("last_result"), rs.getInt("attempts")))
                .optional()
                .orElse(null);
        return new DispatchHistory(offers, assignment, job);
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
