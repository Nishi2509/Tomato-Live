package com.tomatolive.identity.internal;

import java.util.UUID;

/** One row of the restaurant list (REQ-015). */
record RestaurantSummary(UUID id, String name, double lat, double lng, int defaultPrepMinutes) {}
