package com.tomatolive.dispatch.batching;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.UUID;

/** An order's two stops; {@code pickedUp} orders no longer have a pickup ahead of them. */
public record BatchOrder(UUID orderId, GeoPoint pickup, GeoPoint drop, boolean pickedUp) {}
