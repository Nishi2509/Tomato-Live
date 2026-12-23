package com.tomatolive.dispatch.surge;

import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** One grouped, lock-free SELECT over the demand-side orders (index ix_orders_cell_demand). */
@Repository
class DemandRepository {

    private final JdbcClient jdbc;

    DemandRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * demand(cell) = READY orders without a rider + 0.5 x ACCEPTED orders (food soon ready), ADR-0014.
     * A plain SELECT takes no row locks, so it can never block or be blocked by dispatch.
     */
    Map<String, Double> demandByCell() {
        Map<String, Double> out = new HashMap<>();
        jdbc.sql("""
                SELECT cell,
                       sum(CASE WHEN status = 'READY' THEN 1.0 ELSE 0.5 END) AS demand
                  FROM orders
                 WHERE (status = 'READY' AND rider_id IS NULL) OR status = 'ACCEPTED'
                 GROUP BY cell
                """).query(rs -> {
            out.put(rs.getString("cell"), rs.getDouble("demand"));
        });
        return out;
    }
}
