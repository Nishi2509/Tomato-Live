package com.tomatolive.identity.internal;

import com.tomatolive.shared.approval.ApprovalStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin")
class AdminUserController {

    private final AdminUserService users;
    private final RiderPresence presence;

    AdminUserController(AdminUserService users, RiderPresence presence) {
        this.users = users;
        this.presence = presence;
    }

    @GetMapping("/api/admin/users")
    @Operation(
            summary = "List customers, riders or restaurants (ADMIN only)",
            description = "Newest first. status applies to RIDER and RESTAURANT; q matches name or email,"
                    + " case-insensitive; size up to 100. pending counts the role's PENDING accounts.")
    AdminUserPage list(
            @RequestParam UserRole role,
            @RequestParam(required = false) ApprovalStatus status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        AdminUserPage found = users.list(role, status, q, page, size);
        return new AdminUserPage(
                presence.apply(found.items()), found.page(), found.size(), found.total(), found.pending());
    }

    @PatchMapping("/api/admin/users/{actorId}")
    @Operation(
            summary = "Edit a customer, rider or restaurant (ADMIN only)",
            description = "Same fields and rules as PATCH /api/me/profile, by the target account's role. Email, role,"
                    + " approval and password are not editable. 400 invalid, 404 unknown, 409 restaurant name taken.")
    AdminUserItem update(@PathVariable UUID actorId, @Valid @RequestBody ProfileUpdateRequest request) {
        return presence.apply(List.of(users.update(actorId, request))).get(0);
    }

    @PostMapping("/api/admin/approvals/{actorId}/approve")
    @Operation(
            summary = "Approve a restaurant or rider (ADMIN only)",
            description = "Idempotent; a rejected account can be approved later. 404 unknown, 409 not-approvable.")
    AdminUserItem approve(@PathVariable UUID actorId) {
        return reviewed(actorId, ApprovalStatus.APPROVED, null);
    }

    @PostMapping("/api/admin/approvals/{actorId}/reject")
    @Operation(
            summary = "Reject a restaurant or rider with a reason (ADMIN only)",
            description = "Rejecting again replaces the reason. 400 missing or long reason, 404 unknown,"
                    + " 409 not-approvable.")
    AdminUserItem reject(@PathVariable UUID actorId, @Valid @RequestBody RejectRequest request) {
        return reviewed(actorId, ApprovalStatus.REJECTED, request.reason());
    }

    /** Presence is read after the review transaction has committed. */
    private AdminUserItem reviewed(UUID actorId, ApprovalStatus decision, String reason) {
        return presence.apply(List.of(users.review(actorId, decision, reason))).get(0);
    }
}
