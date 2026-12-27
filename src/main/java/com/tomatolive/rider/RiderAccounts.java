package com.tomatolive.rider;

import com.tomatolive.shared.approval.ApprovalStatus;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** A rider's account and approval data (REQ-023, REQ-025). Every call joins the caller's transaction. */
public interface RiderAccounts {

    /** Inserts the {@code rider} row for an existing RIDER user; {@code phone} may be null. */
    void create(UUID userId, int capacity, String phone, ApprovalStatus status);

    /** Records an admin decision; false if there is no such rider. {@code reason} is null on approval. */
    boolean review(UUID riderId, ApprovalStatus status, String reason, Instant reviewedAt);

    /** The rider's phone number; empty if none is stored or there is no such rider. */
    Optional<String> phone(UUID riderId);

    /** Replaces the phone number, null removing it; false if there is no such rider. */
    boolean updatePhone(UUID riderId, String phone);
}
