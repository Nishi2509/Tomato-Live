package com.tomatolive.rider.internal;

import com.tomatolive.rider.RiderAccounts;
import com.tomatolive.shared.approval.ApprovalStatus;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class RiderAccountsImpl implements RiderAccounts {

    private final JdbcClient jdbc;

    RiderAccountsImpl(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void create(UUID userId, int capacity, String phone, ApprovalStatus status) {
        jdbc.sql("INSERT INTO rider (id, capacity, phone, approval_status) VALUES (:id, :capacity, :phone, :status)")
                .param("id", userId)
                .param("capacity", capacity)
                .param("phone", phone)
                .param("status", status.name())
                .update();
    }

    @Override
    @Transactional
    public boolean review(UUID riderId, ApprovalStatus status, String reason, Instant reviewedAt) {
        return jdbc.sql("UPDATE rider SET approval_status = :status, rejection_reason = :reason,"
                                + " reviewed_at = :at, version = version + 1 WHERE id = :id")
                        .param("status", status.name())
                        .param("reason", reason)
                        .param("at", Timestamp.from(reviewedAt))
                        .param("id", riderId)
                        .update()
                == 1;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> phone(UUID riderId) {
        return jdbc.sql("SELECT phone FROM rider WHERE id = :id AND phone IS NOT NULL")
                .param("id", riderId)
                .query(String.class)
                .optional();
    }

    @Override
    @Transactional
    public boolean updatePhone(UUID riderId, String phone) {
        return jdbc.sql("UPDATE rider SET phone = :phone, version = version + 1 WHERE id = :id")
                        .param("phone", phone)
                        .param("id", riderId)
                        .update()
                == 1;
    }
}
