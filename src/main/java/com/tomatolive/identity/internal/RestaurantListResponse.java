package com.tomatolive.identity.internal;

import java.util.List;

/** {@code filteredByDistance} tells a client whether an empty list means "none in range" or "none at all". */
record RestaurantListResponse(List<RestaurantSummary> items, boolean filteredByDistance) {}
