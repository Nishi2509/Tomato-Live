package com.tomatolive.order.infrastructure;

import com.tomatolive.order.LockedOrder;
import com.tomatolive.order.OrderItemView;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderView;
import com.tomatolive.shared.geo.GeoPoint;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL on orders, order_item and order_status_history. Plain JdbcClient: the guarded updates must not go through an entity cache. */
@Repository
public class OrderRepository {

    private static final String SELECT_ORDER = "SELECT * FROM orders";

    private final JdbcClient jdbc;

    OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record NewOrder(
            UUID id,
            UUID customerId,
            UUID restaurantId,
            BigDecimal total,
            GeoPoint pickup,
            GeoPoint drop,
            String cell,
            int prepMinutes) {}

    public record NewItem(UUID menuItemId, String name, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {}

    public void insert(NewOrder o, List<NewItem> items, UUID actorId, String actorRole) {
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, restaurant_id, status, payment_status, total,
                                    pickup_lat, pickup_lng, drop_lat, drop_lng, cell, prep_minutes)
                VALUES (:id, :customer, :restaurant, 'PLACED', 'UNPAID', :total,
                        :plat, :plng, :dlat, :dlng, :cell, :prep)
                """)
                .param("id", o.id())
                .param("customer", o.customerId())
                .param("restaurant", o.restaurantId())
                .param("total", o.total())
                .param("plat", o.pickup().lat())
                .param("plng", o.pickup().lng())
                .param("dlat", o.drop().lat())
                .param("dlng", o.drop().lng())
                .param("cell", o.cell())
                .param("prep", o.prepMinutes())
                .update();
        for (NewItem item : items) {
            jdbc.sql("""
                    INSERT INTO order_item (id, order_id, menu_item_id, name, quantity, unit_price, line_total)
                    VALUES (:id, :order, :menu, :name, :qty, :unit, :line)
                    """)
                    .param("id", UUID.randomUUID())
                    .param("order", o.id())
                    .param("menu", item.menuItemId())
                    .param("name", item.name())
                    .param("qty", item.quantity())
                    .param("unit", item.unitPrice())
                    .param("line", item.lineTotal())
                    .update();
        }
        addHistory(o.id(), null, OrderStatus.PLACED, actorId, actorRole, null);
    }

    public void addHistory(UUID orderId, OrderStatus from, OrderStatus to, UUID actorId, String role, String note) {
        jdbc.sql("""
                INSERT INTO order_status_history (order_id, from_status, to_status, actor_id, actor_role, note)
                VALUES (:order, :from, :to, :actor, :role, :note)
                """)
                .param("order", orderId)
                .param("from", from == null ? null : from.name())
                .param("to", to.name())
                .param("actor", actorId)
                .param("role", role)
                .param("note", note)
                .update();
    }

    public Optional<OrderView> find(UUID id) {
        List<OrderView> orders = jdbc.sql(SELECT_ORDER + " WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> map(rs))
                .list();
        return orders.isEmpty()
                ? Optional.empty()
                : Optional.of(withItems(orders).get(0));
    }

    /** Orders of one party, newest first. {@code column} is a fixed internal column name, never user input. */
    public List<OrderView> page(String column, UUID owner, int limit, long offset) {
        String where = column == null ? "" : " WHERE " + column + " = :owner";
        var spec = jdbc.sql(SELECT_ORDER + where + " ORDER BY placed_at DESC, id LIMIT :limit OFFSET :offset");
        if (column != null) {
            spec = spec.param("owner", owner);
        }
        List<OrderView> orders = spec.param("limit", limit)
                .param("offset", offset)
                .query((rs, n) -> map(rs))
                .list();
        return withItems(orders);
    }

    public long count(String column, UUID owner) {
        if (column == null) {
            return jdbc.sql("SELECT count(*) FROM orders").query(Long.class).single();
        }
        return jdbc.sql("SELECT count(*) FROM orders WHERE " + column + " = :owner")
                .param("owner", owner)
                .query(Long.class)
                .single();
    }

    public Optional<LockedOrder> lock(UUID id) {
        return jdbc.sql("""
                SELECT id, status, customer_id, rider_id, pickup_lat, pickup_lng, drop_lat, drop_lng, cell
                  FROM orders WHERE id = :id FOR UPDATE
                """)
                .param("id", id)
                .query((rs, n) -> new LockedOrder(
                        rs.getObject("id", UUID.class),
                        OrderStatus.valueOf(rs.getString("status")),
                        rs.getObject("customer_id", UUID.class),
                        rs.getObject("rider_id", UUID.class),
                        new GeoPoint(rs.getDouble("pickup_lat"), rs.getDouble("pickup_lng")),
                        new GeoPoint(rs.getDouble("drop_lat"), rs.getDouble("drop_lng")),
                        rs.getString("cell")))
                .optional();
    }

    public boolean claim(UUID orderId, UUID riderId) {
        return jdbc.sql("""
                UPDATE orders SET rider_id = :rider, assigned_at = clock_timestamp(), version = version + 1
                 WHERE id = :id AND status = 'READY' AND rider_id IS NULL
                """).param("rider", riderId).param("id", orderId).update() == 1;
    }

    public boolean release(UUID orderId, UUID riderId) {
        return jdbc.sql("""
                UPDATE orders SET rider_id = NULL, assigned_at = NULL, version = version + 1
                 WHERE id = :id AND rider_id = :rider AND status = 'READY'
                """).param("rider", riderId).param("id", orderId).update() == 1;
    }

    /**
     * The guarded status change: succeeds only while the order is still in {@code from}. The
     * timestamp column is picked from a fixed switch, never from input.
     *
     * @param prepMinutes only used (and required) for ACCEPTED
     * @param promisedAt only used for ACCEPTED
     * @param cancelReason only used for CANCELLED
     * @return false when another transaction moved the order first
     */
    public boolean transition(
            UUID id,
            OrderStatus from,
            OrderStatus to,
            Instant at,
            Integer prepMinutes,
            Instant promisedAt,
            String cancelReason) {
        String extra = switch (to) {
            case ACCEPTED -> ", accepted_at = :at, prep_minutes = :prep, promised_at = :promised";
            case READY -> ", ready_at = :at";
            case PICKED_UP -> ", picked_up_at = :at";
            case DELIVERED -> ", delivered_at = :at";
            case CANCELLED -> ", cancelled_at = :at, cancel_reason = :reason";
            case PLACED -> throw new IllegalArgumentException("PLACED is not a transition target");
        };
        var spec = jdbc.sql("UPDATE orders SET status = :to, version = version + 1" + extra
                        + " WHERE id = :id AND status = :from")
                .param("to", to.name())
                .param("from", from.name())
                .param("id", id);
        spec = spec.param("at", Timestamp.from(at));
        if (to == OrderStatus.ACCEPTED) {
            spec = spec.param("prep", prepMinutes).param("promised", Timestamp.from(promisedAt));
        }
        if (to == OrderStatus.CANCELLED) {
            spec = spec.param("reason", cancelReason);
        }
        return spec.update() == 1;
    }

    /** Payment facts of an order under a row lock. */
    public record PaymentState(BigDecimal total, String paymentStatus, OrderStatus status) {}

    public Optional<PaymentState> lockPaymentState(UUID orderId) {
        return jdbc.sql("SELECT total, payment_status, status FROM orders WHERE id = :id FOR UPDATE")
                .param("id", orderId)
                .query((rs, n) -> new PaymentState(
                        rs.getBigDecimal("total"),
                        rs.getString("payment_status"),
                        OrderStatus.valueOf(rs.getString("status"))))
                .optional();
    }

    /** @return the DB timestamp of the update */
    public Instant markPaid(UUID orderId) {
        return jdbc.sql("""
                UPDATE orders SET payment_status = 'PAID', paid_at = now(), version = version + 1
                 WHERE id = :id RETURNING paid_at
                """)
                .param("id", orderId)
                .query((rs, n) -> rs.getTimestamp("paid_at").toInstant())
                .single();
    }

    private List<OrderView> withItems(List<OrderView> orders) {
        if (orders.isEmpty()) {
            return orders;
        }
        Collection<UUID> ids = orders.stream().map(OrderView::id).toList();
        Map<UUID, List<OrderItemView>> byOrder = new HashMap<>();
        jdbc.sql("SELECT * FROM order_item WHERE order_id IN (:ids) ORDER BY name, id")
                .param("ids", ids)
                .query(rs -> {
                    byOrder.computeIfAbsent(rs.getObject("order_id", UUID.class), k -> new ArrayList<>())
                            .add(new OrderItemView(
                                    rs.getObject("id", UUID.class),
                                    rs.getObject("menu_item_id", UUID.class),
                                    rs.getString("name"),
                                    rs.getInt("quantity"),
                                    rs.getBigDecimal("unit_price"),
                                    rs.getBigDecimal("line_total")));
                });
        return orders.stream()
                .map(o -> new OrderView(
                        o.id(),
                        o.customerId(),
                        o.restaurantId(),
                        o.riderId(),
                        o.status(),
                        o.paymentStatus(),
                        o.total(),
                        o.currency(),
                        o.pickup(),
                        o.drop(),
                        o.cell(),
                        o.prepMinutes(),
                        o.placedAt(),
                        o.paidAt(),
                        o.acceptedAt(),
                        o.readyAt(),
                        o.assignedAt(),
                        o.pickedUpAt(),
                        o.deliveredAt(),
                        o.cancelledAt(),
                        o.cancelReason(),
                        o.promisedAt(),
                        byOrder.getOrDefault(o.id(), List.of())))
                .toList();
    }

    private static OrderView map(ResultSet rs) throws SQLException {
        return new OrderView(
                rs.getObject("id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("restaurant_id", UUID.class),
                rs.getObject("rider_id", UUID.class),
                OrderStatus.valueOf(rs.getString("status")),
                rs.getString("payment_status"),
                rs.getBigDecimal("total"),
                rs.getString("currency"),
                new GeoPoint(rs.getDouble("pickup_lat"), rs.getDouble("pickup_lng")),
                new GeoPoint(rs.getDouble("drop_lat"), rs.getDouble("drop_lng")),
                rs.getString("cell"),
                rs.getInt("prep_minutes"),
                instant(rs, "placed_at"),
                instant(rs, "paid_at"),
                instant(rs, "accepted_at"),
                instant(rs, "ready_at"),
                instant(rs, "assigned_at"),
                instant(rs, "picked_up_at"),
                instant(rs, "delivered_at"),
                instant(rs, "cancelled_at"),
                rs.getString("cancel_reason"),
                instant(rs, "promised_at"),
                List.of());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
