package com.tomatolive.order.application;

import com.tomatolive.shared.geo.GeoPoint;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** A validated create-order request. {@code delivery} is null when the customer's home should be used. */
public record CreateOrderCommand(UUID restaurantId, List<Line> items, GeoPoint delivery) {

    /** A requested line; {@code itemId} may be any client string (it is only matched against the menu). */
    public record Line(String itemId, String name, int quantity, BigDecimal price) {}
}
