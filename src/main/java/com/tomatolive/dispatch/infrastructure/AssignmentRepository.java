package com.tomatolive.dispatch.infrastructure;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL on {@code assignment}. Every status change is guarded by {@code status = 'ACTIVE'}, so a
 * repeated call changes nothing. Writes run inside the caller's transaction, with the order row
 * already locked.
 */
@Repository
public class AssignmentRepository {

    private final JdbcClient jdbc;

    AssignmentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** ux_assignment_active and uq_assignment_offer back this up; a violation means a bug, not a race. */
    public void insertActive(UUID orderId, UUID riderId, UUID offerId) {
        jdbc.sql("""
                INSERT INTO assignment (id, order_id, rider_id, offer_id, status, assigned_at)
                VALUES (:id, :order, :rider, :offer, 'ACTIVE', clock_timestamp())
                """)
                .param("id", UUID.randomUUID())
                .param("order", orderId)
                .param("rider", riderId)
                .param("offer", offerId)
                .update();
    }

    /** ACTIVE to COMPLETED (delivered); returns the rider whose active load must be released. */
    public Optional<UUID> complete(UUID orderId) {
        return end(orderId, "COMPLETED");
    }

    /** ACTIVE to CANCELLED (order cancelled); returns the rider whose active load must be released. */
    public Optional<UUID> cancel(UUID orderId) {
        return end(orderId, "CANCELLED");
    }

    private Optional<UUID> end(UUID orderId, String status) {
        return jdbc.sql("""
                UPDATE assignment SET status = :status, ended_at = clock_timestamp()
                 WHERE order_id = :order AND status = 'ACTIVE'
                RETURNING rider_id
                """)
                .param("status", status)
                .param("order", orderId)
                .query(UUID.class)
                .optional();
    }
}
