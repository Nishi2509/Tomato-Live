package com.tomatolive.rider.internal;

import com.tomatolive.rider.RiderProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class RiderProvisioningImpl implements RiderProvisioning {

    private final JdbcTemplate jdbc;
    private final RiderLocationService locations;

    RiderProvisioningImpl(JdbcTemplate jdbc, RiderLocationService locations) {
        this.jdbc = jdbc;
        this.locations = locations;
    }

    @Override
    @Transactional
    public void createRiders(List<UUID> userIds, int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1");
        }
        jdbc.batchUpdate("INSERT INTO rider (id, capacity) VALUES (?, ?)", userIds, 500, (ps, id) -> {
            ps.setObject(1, id);
            ps.setInt(2, capacity);
        });
    }

    @Override
    public void placeOnline(List<UUID> riderIds, List<GeoPoint> positions) {
        if (riderIds.size() != positions.size()) {
            throw new IllegalArgumentException("riderIds and positions differ in size");
        }
        for (int i = 0; i < riderIds.size(); i++) {
            locations.ping(riderIds.get(i), positions.get(i), null, null, (Instant) null);
        }
    }
}
