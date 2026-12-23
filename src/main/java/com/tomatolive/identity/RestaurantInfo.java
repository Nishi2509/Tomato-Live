package com.tomatolive.identity;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.UUID;

/** Read model of a restaurant for other modules. */
public record RestaurantInfo(UUID id, String name, GeoPoint location, String cell, int defaultPrepMinutes) {}
