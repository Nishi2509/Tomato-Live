package com.tomatolive.rider;

import com.tomatolive.shared.approval.ApprovalStatus;
import java.time.Instant;
import java.util.UUID;

/** Writes to a rider's account and approval data (REQ-023, REQ-025). Both join the caller's transaction. */
public interface RiderAccounts {

    /** Inserts the {@code rider} row for an existing RIDER user; {@code phone} may be null. */
    void create(UUID userId, int capacity, String phone, ApprovalStatus status);

    /** Records an admin decision; false if there is no such rider. {@code reason} is null on approval. */
    boolean review(UUID riderId, ApprovalStatus status, String reason, Instant reviewedAt);
}
