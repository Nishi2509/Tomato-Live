package com.tomatolive.order;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.UUID;

/** The order fields dispatch needs while it holds the row lock. */
public record LockedOrder(
        UUID id, OrderStatus status, UUID customerId, UUID riderId, GeoPoint pickup, GeoPoint drop, String cell) {}
