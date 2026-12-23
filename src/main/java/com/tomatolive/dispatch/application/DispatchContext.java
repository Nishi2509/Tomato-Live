package com.tomatolive.dispatch.application;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.UUID;

/**
 * What a {@link CandidatePolicy} may look at when ranking riders for one order. {@code surgeLevel}
 * is the level of the order's cell, read once per iteration so the radius steps and the level
 * stored on the offer always agree.
 */
public record DispatchContext(UUID orderId, GeoPoint pickup, String cell, String surgeLevel) {

    public static final String NORMAL = "NORMAL";

    public DispatchContext(UUID orderId, GeoPoint pickup, String cell) {
        this(orderId, pickup, cell, NORMAL);
    }
}
