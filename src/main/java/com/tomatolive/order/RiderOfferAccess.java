package com.tomatolive.order;

import java.util.UUID;

/**
 * Hook implemented by dispatch so a rider holding an open offer may read the order (pickup and
 * drop) before accepting. It keeps the module dependency one-way: order asks, dispatch answers.
 */
public interface RiderOfferAccess {

    /** True if the rider has a PENDING, not yet expired offer for the order. */
    boolean hasPendingOffer(UUID riderId, UUID orderId);
}
