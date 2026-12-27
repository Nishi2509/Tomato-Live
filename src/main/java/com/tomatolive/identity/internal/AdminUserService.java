package com.tomatolive.identity.internal;

import com.tomatolive.rider.RiderAccounts;
import com.tomatolive.shared.approval.ApprovalStatus;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Admin user lists and onboarding decisions (REQ-023, REQ-024). */
@Service
class AdminUserService {

    private final AdminUserQueries queries;
    private final AppUserRepository users;
    private final RiderAccounts riders;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final ProfileService profiles;

    AdminUserService(
            AdminUserQueries queries,
            AppUserRepository users,
            RiderAccounts riders,
            JdbcClient jdbc,
            Clock clock,
            ProfileService profiles) {
        this.profiles = profiles;
        this.queries = queries;
        this.users = users;
        this.riders = riders;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    AdminUserPage list(UserRole role, ApprovalStatus status, String q, int page, int size) {
        if (status != null && role == UserRole.CUSTOMER) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "status applies to RIDER and RESTAURANT only.");
        }
        // Postgres rejects NUL in text; it can not match anything anyway
        String needle = q == null || q.isBlank() ? null : q.replace("\0", "").strip();
        long pending = role == UserRole.CUSTOMER ? 0 : queries.count(role, ApprovalStatus.PENDING, null);
        return new AdminUserPage(
                queries.page(role, status, needle, page, size),
                page,
                size,
                queries.count(role, status, needle),
                pending);
    }

    /** Edits a listed account (admins are not listed) with the fields of its role; returns the updated row. */
    @Transactional
    AdminUserItem update(UUID actorId, ProfileUpdateRequest request) {
        AppUser user =
                users.findById(actorId).filter(u -> u.getRole() != Role.ADMIN).orElseThrow(AdminUserService::notFound);
        profiles.apply(actorId, user.getRole(), request);
        return queries.find(UserRole.valueOf(user.getRole().name()), actorId).orElseThrow(AdminUserService::notFound);
    }

    /** Records the decision ({@code reason} is null on approval) and returns the updated list row. */
    @Transactional
    AdminUserItem review(UUID actorId, ApprovalStatus decision, String reason) {
        AppUser user = users.findById(actorId).orElseThrow(AdminUserService::notFound);
        if (user.getRole() != Role.RIDER && user.getRole() != Role.RESTAURANT) {
            throw new ApiException(
                    ErrorCode.NOT_APPROVABLE, "Only restaurants and riders can be approved or rejected.");
        }
        Instant now = clock.instant();
        boolean found = user.getRole() == Role.RIDER
                ? riders.review(actorId, decision, reason, now)
                : reviewRestaurant(actorId, decision, reason, now);
        if (!found) {
            throw notFound();
        }
        return queries.find(UserRole.valueOf(user.getRole().name()), actorId).orElseThrow(AdminUserService::notFound);
    }

    private boolean reviewRestaurant(UUID id, ApprovalStatus decision, String reason, Instant now) {
        return jdbc.sql("UPDATE restaurant SET approval_status = :status, rejection_reason = :reason,"
                                + " reviewed_at = :at WHERE id = :id")
                        .param("status", decision.name())
                        .param("reason", reason)
                        .param("at", Timestamp.from(now))
                        .param("id", id)
                        .update()
                == 1;
    }

    private static ApiException notFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "Account not found.");
    }
}
