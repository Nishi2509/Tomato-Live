package com.tomatolive.rider;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Read side of the location store (Redis GEO plus presence). */
public interface RiderLocator {

    /**
     * Online riders within {@code radiusM} of {@code point}, nearest first, at most {@code limit}.
     * "Online" is exact (checked against presence), not dependent on the offline sweeper.
     */
    List<NearbyRider> nearbyOnline(GeoPoint point, double radiusM, int limit);

    /** Last known position, including for offline riders (online=false); empty if never pinged. */
    Optional<RiderPosition> position(UUID riderId);

    /** Which of these riders are online now, with the same rule as {@link #nearbyOnline}, in one round trip. */
    Set<UUID> online(Collection<UUID> riderIds);
}
