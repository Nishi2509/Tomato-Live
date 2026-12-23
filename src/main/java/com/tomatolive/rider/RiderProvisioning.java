package com.tomatolive.rider;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.List;
import java.util.UUID;

/** Bulk creation of rider profiles and putting them online, for the eval hook and tests. */
public interface RiderProvisioning {

    /** Inserts {@code rider} rows (zero load) for existing RIDER users, in one transaction. */
    void createRiders(List<UUID> userIds, int capacity);

    /** Marks riders online at the given positions (same effect as a ping at the current time). */
    void placeOnline(List<UUID> riderIds, List<GeoPoint> positions);
}
