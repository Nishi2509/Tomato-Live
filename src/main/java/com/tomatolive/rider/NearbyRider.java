package com.tomatolive.rider;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.UUID;

/** An online rider found by {@link RiderLocator#nearbyOnline}, with the straight-line distance. */
public record NearbyRider(UUID riderId, GeoPoint position, double distanceMeters) {}
