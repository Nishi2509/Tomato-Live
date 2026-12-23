package com.tomatolive.tracking.sse;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** One read for the periodic catch-up: the current status and rider of many orders. */
@Component
class StatusQuery {

    record Row(UUID id, String status, UUID riderId) {}

    private final JdbcClient jdbc;

    StatusQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Row> find(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT id, status, rider_id FROM orders WHERE id IN (:ids)")
                .param("ids", ids)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)))
                .list();
    }
}
