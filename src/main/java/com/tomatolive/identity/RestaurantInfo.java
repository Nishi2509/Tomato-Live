package com.tomatolive.identity;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.UUID;

/** Read model of a restaurant for other modules. {@code approved} gates ordering (REQ-023). */
public record RestaurantInfo(
        UUID id, String name, GeoPoint location, String cell, int defaultPrepMinutes, boolean approved) {}
