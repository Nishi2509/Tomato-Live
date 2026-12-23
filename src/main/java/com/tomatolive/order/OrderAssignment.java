package com.tomatolive.order;

import java.util.Optional;
import java.util.UUID;

/**
 * Order-side primitives of dispatch (ADR-0008). All methods require an active transaction and are
 * meant to be called in the lock order order, offer, rider, dispatch_job.
 */
public interface OrderAssignment {

    /** {@code SELECT ... FOR UPDATE} on the order; empty if it does not exist. */
    Optional<LockedOrder> lock(UUID orderId);

    /**
     * Guarded claim: sets the rider only if the order is READY with no rider.
     *
     * @return true if exactly this call assigned the rider
     */
    boolean claim(UUID orderId, UUID riderId);

    /**
     * Guarded release: clears the rider only if it is still this rider and the order is READY
     * (not yet picked up).
     *
     * @return true if the rider was removed
     */
    boolean release(UUID orderId, UUID riderId);
}
