package com.tomatolive.dispatch.batching;

import com.tomatolive.shared.geo.GeoPoint;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Plain reads for batching. No FOR UPDATE and no write: the geometry of a rider's held orders is
 * only used to decide candidacy, and the reserve that follows is what guards capacity (ADR-0008).
 */
@Repository
class BatchingQueries {

    private final JdbcClient jdbc;

    BatchingQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<BatchOrder> order(UUID orderId) {
        return jdbc.sql("""
                SELECT id, status, pickup_lat, pickup_lng, drop_lat, drop_lng FROM orders WHERE id = :id
                """).param("id", orderId).query((rs, n) -> map(rs)).optional();
    }

    /** Orders each rider holds: accepted and not delivered, plus orders with an open offer to them. */
    Map<UUID, List<BatchOrder>> heldBy(Collection<UUID> riderIds) {
        Map<UUID, List<BatchOrder>> held = new HashMap<>();
        if (riderIds.isEmpty()) {
            return held;
        }
        jdbc.sql("""
                SELECT o.rider_id AS holder, o.id, o.status, o.pickup_lat, o.pickup_lng, o.drop_lat, o.drop_lng
                  FROM orders o
                 WHERE o.rider_id = ANY(:ids) AND o.status IN ('READY', 'PICKED_UP')
                UNION ALL
                SELECT f.rider_id AS holder, o.id, o.status, o.pickup_lat, o.pickup_lng, o.drop_lat, o.drop_lng
                  FROM offer f JOIN orders o ON o.id = f.order_id
                 WHERE f.rider_id = ANY(:ids) AND f.status = 'PENDING'
                """).param("ids", riderIds.toArray(UUID[]::new)).query(rs -> {
            held.computeIfAbsent(rs.getObject("holder", UUID.class), k -> new java.util.ArrayList<>())
                    .add(map(rs));
        });
        return held;
    }

    /** The rider's accepted, undelivered orders (what the route is made of). */
    List<BatchOrder> activeOrders(UUID riderId) {
        return jdbc.sql("""
                SELECT id, status, pickup_lat, pickup_lng, drop_lat, drop_lng
                  FROM orders WHERE rider_id = :rider AND status IN ('READY', 'PICKED_UP')
                """).param("rider", riderId).query((rs, n) -> map(rs)).list();
    }

    private static BatchOrder map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new BatchOrder(
                rs.getObject("id", UUID.class),
                new GeoPoint(rs.getDouble("pickup_lat"), rs.getDouble("pickup_lng")),
                new GeoPoint(rs.getDouble("drop_lat"), rs.getDouble("drop_lng")),
                "PICKED_UP".equals(rs.getString("status")));
    }
}
