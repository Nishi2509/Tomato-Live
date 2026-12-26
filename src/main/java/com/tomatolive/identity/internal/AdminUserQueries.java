package com.tomatolive.identity.internal;

import com.tomatolive.shared.approval.ApprovalStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain reads for the admin user lists. The SQL fragments are constants; every caller value is a parameter. */
@Repository
class AdminUserQueries {

    private record Source(String columns, String from, String name) {}

    private static final Source CUSTOMERS =
            new Source("c.home_lat, c.home_lng", "app_user u JOIN customer c ON c.id = u.id", "u.display_name");
    private static final Source RIDERS = new Source(
            "p.approval_status, p.rejection_reason, p.phone, p.capacity, p.active_load",
            "app_user u JOIN rider p ON p.id = u.id",
            "u.display_name");
    private static final Source RESTAURANTS = new Source(
            "p.approval_status, p.rejection_reason, p.lat, p.lng, p.default_prep_minutes,"
                    + " (SELECT count(*) FROM menu_item m WHERE m.restaurant_id = p.id) AS menu_items",
            "app_user u JOIN restaurant p ON p.id = u.id",
            "p.name");

    private final JdbcClient jdbc;

    AdminUserQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<AdminUserItem> page(UserRole role, ApprovalStatus status, String q, int page, int size) {
        Source source = source(role);
        Map<String, Object> params = new HashMap<>();
        String sql = select(role, source) + where(source, role, status, q, params)
                + " ORDER BY u.created_at DESC, u.id DESC LIMIT :limit OFFSET :offset";
        params.put("limit", size);
        params.put("offset", (long) page * size);
        return jdbc.sql(sql).params(params).query((rs, n) -> map(role, rs)).list();
    }

    long count(UserRole role, ApprovalStatus status, String q) {
        Source source = source(role);
        Map<String, Object> params = new HashMap<>();
        String sql = "SELECT count(*) FROM " + source.from() + where(source, role, status, q, params);
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    Optional<AdminUserItem> find(UserRole role, UUID id) {
        return jdbc.sql(select(role, source(role)) + " WHERE u.id = :id")
                .param("id", id)
                .query((rs, n) -> map(role, rs))
                .optional();
    }

    private static Source source(UserRole role) {
        return switch (role) {
            case CUSTOMER -> CUSTOMERS;
            case RIDER -> RIDERS;
            case RESTAURANT -> RESTAURANTS;
        };
    }

    private static String select(UserRole role, Source source) {
        return "SELECT u.id, " + source.name() + " AS name, u.email, u.created_at, " + source.columns() + " FROM "
                + source.from();
    }

    private static String where(
            Source source, UserRole role, ApprovalStatus status, String q, Map<String, Object> params) {
        StringBuilder where = new StringBuilder(" WHERE u.role = :role");
        params.put("role", role.name());
        if (status != null) {
            where.append(" AND p.approval_status = :status");
            params.put("status", status.name());
        }
        if (q != null) {
            // strpos, not LIKE: % and _ typed by the admin are ordinary characters
            where.append(" AND (strpos(lower(")
                    .append(source.name())
                    .append("), lower(:q)) > 0 OR strpos(lower(coalesce(u.email, '')), lower(:q)) > 0)");
            params.put("q", q);
        }
        return where.toString();
    }

    private AdminUserItem map(UserRole role, ResultSet rs) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String name = rs.getString("name");
        String email = rs.getString("email");
        var createdAt = rs.getTimestamp("created_at").toInstant();
        return switch (role) {
            case CUSTOMER ->
                new AdminUserItem.Customer(
                        id,
                        name,
                        email,
                        role.name(),
                        createdAt,
                        rs.getObject("home_lat", Double.class),
                        rs.getObject("home_lng", Double.class));
            case RIDER ->
                new AdminUserItem.Rider(
                        id,
                        name,
                        email,
                        role.name(),
                        createdAt,
                        rs.getString("approval_status"),
                        rs.getString("rejection_reason"),
                        rs.getString("phone"),
                        rs.getInt("capacity"),
                        rs.getInt("active_load"),
                        false); // presence comes from Redis, added by RiderPresence after the transaction
            case RESTAURANT ->
                new AdminUserItem.Restaurant(
                        id,
                        name,
                        email,
                        role.name(),
                        createdAt,
                        rs.getString("approval_status"),
                        rs.getString("rejection_reason"),
                        rs.getDouble("lat"),
                        rs.getDouble("lng"),
                        rs.getInt("default_prep_minutes"),
                        rs.getInt("menu_items"));
        };
    }
}
