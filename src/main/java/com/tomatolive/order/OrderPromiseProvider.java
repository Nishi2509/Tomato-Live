package com.tomatolive.order;

import java.time.Instant;

/**
 * Hook for the tracking module (T-015) to replace the placeholder promised-delivery time that is
 * stored when a restaurant accepts an order. With no bean registered the order module uses
 * {@code acceptedAt + prep + 25 minutes}.
 */
public interface OrderPromiseProvider {

    Instant promisedAt(OrderView order, int prepMinutes, Instant acceptedAt);
}
