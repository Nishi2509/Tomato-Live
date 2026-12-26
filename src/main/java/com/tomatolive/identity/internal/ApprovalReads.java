package com.tomatolive.identity.internal;

import com.tomatolive.shared.approval.ApprovalStatus;
import com.tomatolive.shared.security.Role;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The approval state of one restaurant or rider; empty for roles that need no approval. */
@Repository
class ApprovalReads {

    record Approval(ApprovalStatus status, String reason) {}

    private final JdbcClient jdbc;

    ApprovalReads(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Approval> of(UUID id, Role role) {
        String table = switch (role) {
            case RESTAURANT -> "restaurant";
            case RIDER -> "rider";
            default -> null;
        };
        if (table == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT approval_status, rejection_reason FROM " + table + " WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Approval(
                        ApprovalStatus.valueOf(rs.getString("approval_status")), rs.getString("rejection_reason")))
                .optional();
    }
}
