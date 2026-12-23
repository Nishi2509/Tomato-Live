package com.tomatolive.order.infrastructure;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the {@code idempotency_key} table (ADR-0012). */
@Repository
public class IdempotencyRepository {

    /** A stored key row. {@code responseBody} is the jsonb text, null while the creating transaction is open. */
    public record Stored(String requestHash, UUID orderId, Integer responseStatus, String responseBody) {}

    private final JdbcClient jdbc;

    IdempotencyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims the key. A concurrent claim of the same key blocks on the unique index until the other
     * transaction ends, then sees its committed row and claims nothing. An expired row is taken over.
     *
     * @return true if this transaction now owns the key
     */
    public boolean claim(UUID customerId, String key, String requestHash) {
        return jdbc.sql("""
                INSERT INTO idempotency_key (customer_id, idem_key, request_hash, expires_at)
                VALUES (:customer, :key, :hash, now() + interval '24 hours')
                ON CONFLICT (customer_id, idem_key) DO UPDATE
                   SET request_hash = EXCLUDED.request_hash, order_id = NULL, response_status = NULL,
                       response_body = NULL, created_at = now(), expires_at = EXCLUDED.expires_at
                 WHERE idempotency_key.expires_at <= now()
                """)
                        .param("customer", customerId)
                        .param("key", key)
                        .param("hash", requestHash)
                        .update()
                == 1;
    }

    public Optional<Stored> find(UUID customerId, String key) {
        return jdbc.sql("""
                SELECT request_hash, order_id, response_status, response_body::text AS body
                  FROM idempotency_key WHERE customer_id = :customer AND idem_key = :key
                """)
                .param("customer", customerId)
                .param("key", key)
                .query((rs, n) -> new Stored(
                        rs.getString("request_hash"),
                        rs.getObject("order_id", UUID.class),
                        (Integer) rs.getObject("response_status"),
                        rs.getString("body")))
                .optional();
    }

    /** Stores the response and returns it as jsonb text, the exact form every replay will return. */
    public String complete(UUID customerId, String key, UUID orderId, int status, String body) {
        return jdbc.sql("""
                UPDATE idempotency_key SET order_id = :order, response_status = :status,
                                           response_body = CAST(:body AS jsonb)
                 WHERE customer_id = :customer AND idem_key = :key
                RETURNING response_body::text
                """)
                .param("order", orderId)
                .param("status", status)
                .param("body", body)
                .param("customer", customerId)
                .param("key", key)
                .query(String.class)
                .single();
    }

    public int deleteExpired() {
        return jdbc.sql("DELETE FROM idempotency_key WHERE expires_at <= now()").update();
    }
}
