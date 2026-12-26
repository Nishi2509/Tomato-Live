package com.tomatolive.identity.internal;

import java.time.Instant;
import java.util.UUID;

/** One row of the admin user list; the fields depend on the role (REQ-024). */
sealed interface AdminUserItem {

    record Customer(UUID id, String name, String email, String role, Instant createdAt, Double homeLat, Double homeLng)
            implements AdminUserItem {}

    record Rider(
            UUID id,
            String name,
            String email,
            String role,
            Instant createdAt,
            String approvalStatus,
            String rejectionReason,
            String phone,
            int capacity,
            int activeLoad,
            boolean online)
            implements AdminUserItem {

        Rider asOnline() {
            return new Rider(
                    id,
                    name,
                    email,
                    role,
                    createdAt,
                    approvalStatus,
                    rejectionReason,
                    phone,
                    capacity,
                    activeLoad,
                    true);
        }
    }

    record Restaurant(
            UUID id,
            String name,
            String email,
            String role,
            Instant createdAt,
            String approvalStatus,
            String rejectionReason,
            double lat,
            double lng,
            int defaultPrepMinutes,
            int menuItems)
            implements AdminUserItem {}
}
