package com.tomatolive.identity;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read-only lookups of actor profiles and menus, for other modules. */
public interface ActorDirectory {

    Optional<RestaurantInfo> restaurant(UUID restaurantId);

    /** The customer's saved home location; empty if the customer is unknown or has none. */
    Optional<GeoPoint> customerHome(UUID customerId);

    boolean customerExists(UUID customerId);

    /** The restaurant's orderable (not hidden) menu ordered by name; empty for an unknown restaurant. */
    List<MenuItemInfo> menu(UUID restaurantId);

    /** The restaurant's hidden items, so order pricing can reject them instead of guessing a price. */
    List<MenuItemInfo> hiddenMenu(UUID restaurantId);
}
