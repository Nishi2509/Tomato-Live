package com.tomatolive.identity;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.List;
import java.util.UUID;

/**
 * Bulk creation of credential-less actors (used by the eval hook). Each call runs in one
 * transaction (joins an outer one) and returns the new ids in input order.
 */
public interface ActorProvisioning {

    List<UUID> createCustomers(List<GeoPoint> homes);

    /** Each restaurant gets its geohash5 cell, a default prep time and a 3-item demo menu. */
    List<UUID> createRestaurants(List<GeoPoint> locations);

    /** Creates only the {@code app_user} rows with role RIDER; the rider module adds the profile rows. */
    List<UUID> createRiderUsers(int count);
}
