package com.tomatolive.support.delay;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** SQL on {@code delay_classification} plus the id list of active orders. */
@Repository
class DelayStore {

    private static final TypeReference<Map<String, Object>> EVIDENCE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;

    DelayStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Stores the latest verdict of a late order. The first detection time is kept; a concurrent
     * sweep on another instance just overwrites with an equally valid verdict.
     */
    void upsert(UUID orderId, DelayVerdict v, Instant at) {
        jdbc.sql("""
                INSERT INTO delay_classification (order_id, primary_reason, secondary_reason, evidence,
                                                  first_detected_at, classified_at)
                VALUES (:order, :primary, :secondary, CAST(:evidence AS jsonb), :at, :at)
                ON CONFLICT (order_id) DO UPDATE
                   SET primary_reason = EXCLUDED.primary_reason,
                       secondary_reason = EXCLUDED.secondary_reason,
                       evidence = EXCLUDED.evidence,
                       classified_at = EXCLUDED.classified_at
                """)
                .param("order", orderId)
                .param("primary", v.primary().name())
                .param("secondary", v.secondary() == null ? null : v.secondary().name(), java.sql.Types.VARCHAR)
                .param("evidence", json.writeValueAsString(v.evidence()))
                .param("at", Timestamp.from(at))
                .update();
    }

    /** The order is no longer a current delay (on time again, or finished). */
    void remove(UUID orderId) {
        jdbc.sql("DELETE FROM delay_classification WHERE order_id = :order")
                .param("order", orderId)
                .update();
    }

    /** Drops rows of delivered or cancelled orders that the sweep no longer visits. */
    int removeFinished() {
        return jdbc.sql("""
                DELETE FROM delay_classification d USING orders o
                 WHERE o.id = d.order_id AND o.status IN ('DELIVERED', 'CANCELLED')
                """).update();
    }

    /** Ids of orders that are not finished, oldest first, at most {@code limit}. */
    List<UUID> activeOrderIds(int limit) {
        return jdbc.sql("""
                SELECT id FROM orders
                 WHERE status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP')
                 ORDER BY placed_at LIMIT :limit
                """)
                .param("limit", limit)
                .query((rs, n) -> rs.getObject("id", UUID.class))
                .list();
    }

    /** Current delays (optionally one primary reason, first detected since a time), newest first. */
    List<StoredDelay> list(DelayReason reason, Instant since, int limit) {
        List<Object> params = new ArrayList<>();
        String sql = "SELECT id, order_id, primary_reason, secondary_reason, CAST(evidence AS text) AS evidence,"
                + " first_detected_at, classified_at FROM delay_classification"
                + where(reason, since, params)
                + " ORDER BY first_detected_at DESC, id DESC LIMIT ?";
        params.add(limit);
        return jdbc.sql(sql)
                .params(params)
                .query((rs, n) -> new StoredDelay(
                        rs.getLong("id"),
                        rs.getObject("order_id", UUID.class),
                        DelayReason.valueOf(rs.getString("primary_reason")),
                        rs.getString("secondary_reason") == null
                                ? null
                                : DelayReason.valueOf(rs.getString("secondary_reason")),
                        evidence(rs.getString("evidence")),
                        rs.getTimestamp("first_detected_at").toInstant(),
                        rs.getTimestamp("classified_at").toInstant()))
                .list();
    }

    /** Orders per primary reason over the same set as {@link #list}. */
    Map<DelayReason, Long> countsPerReason(DelayReason reason, Instant since) {
        List<Object> params = new ArrayList<>();
        String sql = "SELECT primary_reason, count(*) AS n FROM delay_classification"
                + where(reason, since, params)
                + " GROUP BY primary_reason";
        Map<DelayReason, Long> counts = new EnumMap<>(DelayReason.class);
        for (DelayReason r : DelayReason.values()) {
            counts.put(r, 0L);
        }
        jdbc.sql(sql)
                .params(params)
                .query((rs, n) -> {
                    counts.put(DelayReason.valueOf(rs.getString("primary_reason")), rs.getLong("n"));
                    return null;
                })
                .list();
        return counts;
    }

    private static String where(DelayReason reason, Instant since, List<Object> params) {
        List<String> parts = new ArrayList<>();
        if (since != null) {
            parts.add("first_detected_at >= ?");
            params.add(Timestamp.from(since));
        }
        if (reason != null) {
            parts.add("primary_reason = ?");
            params.add(reason.name());
        }
        return parts.isEmpty() ? "" : " WHERE " + String.join(" AND ", parts);
    }

    private Map<String, Object> evidence(String text) {
        return text == null ? Map.of() : json.readValue(text, EVIDENCE);
    }
}
