package com.tomatolive.rider.internal;

import com.tomatolive.rider.RiderCapacity;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Explicit single-statement guarded UPDATEs (ADR-0008). Never load the Rider entity in the same
 * transaction before calling these: the first-level cache would be stale.
 */
@Service
class RiderCapacityImpl implements RiderCapacity {

    private final JdbcClient jdbc;

    RiderCapacityImpl(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public boolean reserve(UUID riderId) {
        return update(
                "UPDATE rider SET pending_offers = pending_offers + 1, version = version + 1"
                        + " WHERE id = :id AND active_load + pending_offers < capacity"
                        + " AND approval_status = 'APPROVED'",
                riderId);
    }

    @Override
    @Transactional
    public boolean convert(UUID riderId) {
        return update(
                "UPDATE rider SET pending_offers = pending_offers - 1, active_load = active_load + 1,"
                        + " version = version + 1 WHERE id = :id AND pending_offers > 0",
                riderId);
    }

    @Override
    @Transactional
    public boolean releasePending(UUID riderId) {
        return update(
                "UPDATE rider SET pending_offers = pending_offers - 1, version = version + 1"
                        + " WHERE id = :id AND pending_offers > 0",
                riderId);
    }

    @Override
    @Transactional
    public boolean releaseActive(UUID riderId) {
        return update(
                "UPDATE rider SET active_load = active_load - 1, version = version + 1"
                        + " WHERE id = :id AND active_load > 0",
                riderId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Integer> freeSlots(Collection<UUID> riderIds) {
        if (riderIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> result = new HashMap<>();
        jdbc.sql("SELECT id, capacity - active_load - pending_offers AS free FROM rider"
                        + " WHERE id = ANY(:ids) AND active_load + pending_offers < capacity"
                        + " AND approval_status = 'APPROVED'")
                .param("ids", riderIds.toArray(UUID[]::new))
                .query(rs -> {
                    result.put(rs.getObject("id", UUID.class), rs.getInt("free"));
                });
        return result;
    }

    private boolean update(String sql, UUID riderId) {
        return jdbc.sql(sql).param("id", riderId).update() == 1;
    }
}
