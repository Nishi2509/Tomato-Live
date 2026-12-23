package com.tomatolive.rider;

import java.util.UUID;

/**
 * The Redis set {@code rider:{id}:orders} of a rider's active orders (ADR-0009). Pings read it, so
 * the location path needs no database. Callers update it only after the database commit.
 */
public interface RiderActiveOrders {

    void add(UUID riderId, UUID orderId);

    void remove(UUID riderId, UUID orderId);
}
