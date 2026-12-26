package com.tomatolive.rider;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Guarded counter updates on the rider row (ADR-0008). Each method is one single-statement UPDATE
 * whose WHERE clause is the guard, so concurrent callers are serialised by the row lock and the
 * loser sees {@code false}. All methods join the caller's transaction.
 */
public interface RiderCapacity {

    /** pending_offers + 1, only for an APPROVED rider with active_load + pending_offers < capacity (REQ-023). */
    boolean reserve(UUID riderId);

    /** An accepted offer: pending_offers - 1 and active_load + 1 (requires a pending offer). */
    boolean convert(UUID riderId);

    /** An offer expired, was declined or withdrawn: pending_offers - 1 (requires one). */
    boolean releasePending(UUID riderId);

    /** A delivered or cancelled order: active_load - 1 (requires one). */
    boolean releaseActive(UUID riderId);

    /** Free slots (capacity - active_load - pending_offers) of those APPROVED riders that have at least one. */
    Map<UUID, Integer> freeSlots(Collection<UUID> riderIds);
}
