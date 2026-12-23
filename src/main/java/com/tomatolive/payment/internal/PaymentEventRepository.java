package com.tomatolive.payment.internal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PaymentEventRepository {

    private final JdbcClient jdbc;

    PaymentEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return true if this call claimed the event id; false if the id was already stored (replay) */
    boolean claim(PaymentEvent e, String auditJson) {
        BigDecimal amount = e.amount() == null ? null : e.amount().setScale(2, RoundingMode.HALF_UP);
        int rows = jdbc.sql("""
                        INSERT INTO payment_event (id, type, order_id, amount, signed_at, result, raw)
                        VALUES (:id, :type, :orderId, :amount, :signedAt, 'IGNORED', CAST(:raw AS jsonb))
                        ON CONFLICT (id) DO NOTHING
                        """)
                .param("id", e.id())
                .param("type", e.type())
                .param("orderId", e.orderId(), java.sql.Types.OTHER)
                .param("amount", amount, java.sql.Types.NUMERIC)
                .param("signedAt", e.signedAt())
                .param("raw", auditJson)
                .update();
        return rows == 1;
    }

    void setResult(String id, String result) {
        jdbc.sql("UPDATE payment_event SET result = :result WHERE id = :id")
                .param("result", result)
                .param("id", id)
                .update();
    }
}
