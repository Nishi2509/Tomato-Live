package com.tomatolive.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.support.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** DB-level backstops for the dispatch, payment and capacity invariants (ADR-0008). */
class SchemaConstraintTests extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void secondPendingOfferForSameOrderIsRejected() {
        UUID order = newOrder("READY", "PAID", null);
        UUID r1 = newRider(2, 0, 0);
        UUID r2 = newRider(2, 0, 0);
        newOffer(order, r1, "PENDING");

        assertViolation(() -> newOffer(order, r2, "PENDING"), "ux_offer_pending");
        // a closed offer next to the pending one is fine
        newOffer(order, r2, "EXPIRED");
    }

    @Test
    void secondActiveAssignmentForSameOrderIsRejected() {
        UUID order = newOrder("READY", "PAID", null);
        UUID r1 = newRider(2, 0, 0);
        UUID r2 = newRider(2, 0, 0);
        newAssignment(order, r1, newOffer(order, r1, "ACCEPTED"), "ACTIVE");

        assertViolation(
                () -> newAssignment(order, r2, newOffer(order, r2, "ACCEPTED"), "ACTIVE"), "ux_assignment_active");
        newAssignment(order, r2, newOffer(order, r2, "ACCEPTED"), "CANCELLED");
    }

    @Test
    void oneOfferBecomesAtMostOneAssignment() {
        UUID order = newOrder("READY", "PAID", null);
        UUID rider = newRider(2, 0, 0);
        UUID offer = newOffer(order, rider, "ACCEPTED");
        newAssignment(order, rider, offer, "COMPLETED");

        assertViolation(() -> newAssignment(order, rider, offer, "CANCELLED"), "uq_assignment_offer");
    }

    @Test
    void riderCannotExceedCapacity() {
        assertViolation(() -> newRider(2, 2, 1), "ck_rider_capacity");

        UUID rider = newRider(2, 1, 1);
        assertViolation(
                () -> jdbc.sql("UPDATE rider SET pending_offers = pending_offers + 1 WHERE id = :id")
                        .param("id", rider)
                        .update(),
                "ck_rider_capacity");
        assertViolation(
                () -> jdbc.sql("UPDATE rider SET pending_offers = -1 WHERE id = :id")
                        .param("id", rider)
                        .update(),
                "ck_rider_capacity");
        assertViolation(() -> newRider(11, 0, 0), "ck_rider_capacity_range");
        assertViolation(() -> newRider(0, 0, 0), "ck_rider_capacity_range");
    }

    @Test
    void guardedReserveUpdateReturnsZeroRowsWhenFull() {
        UUID rider = newRider(2, 1, 1);
        int updated = jdbc.sql("UPDATE rider SET pending_offers = pending_offers + 1"
                        + " WHERE id = :id AND active_load + pending_offers < capacity")
                .param("id", rider)
                .update();
        assertThat(updated).isZero();
    }

    @Test
    void orderCannotBeAcceptedUnpaid() {
        assertViolation(() -> newOrder("ACCEPTED", "UNPAID", null), "ck_paid_before_accept");

        newOrder("PLACED", "UNPAID", null);
        newOrder("CANCELLED", "UNPAID", null);
        newOrder("ACCEPTED", "PAID", null);
    }

    @Test
    void pickedUpOrDeliveredOrderNeedsRider() {
        assertViolation(() -> newOrder("PICKED_UP", "PAID", null), "ck_rider_when_assigned");
        assertViolation(() -> newOrder("DELIVERED", "PAID", null), "ck_rider_when_assigned");

        newOrder("PICKED_UP", "PAID", newRider(2, 0, 0));
    }

    @Test
    void riderOnOrderOnlyAllowedOnceDispatchable() {
        assertViolation(() -> newOrder("ACCEPTED", "PAID", newRider(2, 0, 0)), "ck_rider_only_when_dispatchable");
    }

    @Test
    void unknownStatusValuesAreRejected() {
        assertViolation(() -> newOrder("TELEPORTED", "PAID", null), "ck_order_status");
        assertViolation(() -> newOrder("PLACED", "MAYBE", null), "ck_payment_status");
    }

    @Test
    void negativeQuantityPriceOrTotalIsRejected() {
        UUID order = newOrder("PLACED", "UNPAID", null);
        assertViolation(() -> newItem(order, 0, "10.00"), "ck_item_quantity");
        assertViolation(() -> newItem(order, -1, "10.00"), "ck_item_quantity");
        assertViolation(() -> newItem(order, 1, "-0.01"), "ck_item_unit_price");
        assertViolation(() -> newOrderWithTotal("-1.00"), "ck_order_total");
        newItem(order, 1, "0.00");
    }

    @Test
    void columnTypesMatchTheDataModel() {
        assertThat(columnType("orders", "id")).isEqualTo("uuid");
        assertThat(columnType("orders", "total")).isEqualTo("numeric(10,2)");
        assertThat(columnType("orders", "placed_at")).isEqualTo("timestamp with time zone");
        assertThat(columnType("orders", "pickup_lat")).isEqualTo("double precision");
        assertThat(columnType("menu_item", "price")).isEqualTo("numeric(10,2)");
        assertThat(columnType("order_item", "unit_price")).isEqualTo("numeric(10,2)");
        assertThat(columnType("idempotency_key", "response_body")).isEqualTo("jsonb");
        assertThat(columnType("payment_event", "raw")).isEqualTo("jsonb");
        assertThat(columnType("delay_classification", "evidence")).isEqualTo("jsonb");
        assertThat(columnType("offer", "expires_at")).isEqualTo("timestamp with time zone");
        assertThat(columnType("rider_location_sample", "at")).isEqualTo("timestamp with time zone");
        assertThat(columnType("event_publication", "id")).isEqualTo("uuid");
    }

    // ---- helpers ----

    private String columnType(String table, String column) {
        return jdbc.sql("SELECT format_type(a.atttypid, a.atttypmod) FROM pg_attribute a"
                        + " WHERE a.attrelid = to_regclass(:t) AND a.attname = :c")
                .param("t", table)
                .param("c", column)
                .query(String.class)
                .single();
    }

    private static void assertViolation(Runnable action, String constraint) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                // Postgres quotes constraint names; matching the quoted form keeps
                // "ck_rider_capacity" from also matching "ck_rider_capacity_range".
                .hasMessageContaining("\"" + constraint + "\"");
    }

    private UUID newUser(String role) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO app_user(id, email, role, display_name) VALUES (:id, :email, :role, 'test')")
                .param("id", id)
                .param("email", id + "@test.local")
                .param("role", role)
                .update();
        return id;
    }

    private UUID newRider(int capacity, int activeLoad, int pendingOffers) {
        UUID id = newUser("RIDER");
        jdbc.sql("INSERT INTO rider(id, capacity, active_load, pending_offers)"
                        + " VALUES (:id, :cap, :load, :pending)")
                .param("id", id)
                .param("cap", capacity)
                .param("load", activeLoad)
                .param("pending", pendingOffers)
                .update();
        return id;
    }

    private UUID newCustomer() {
        UUID id = newUser("CUSTOMER");
        jdbc.sql("INSERT INTO customer(id) VALUES (:id)").param("id", id).update();
        return id;
    }

    private UUID newRestaurant() {
        UUID id = newUser("RESTAURANT");
        jdbc.sql("INSERT INTO restaurant(id, name, lat, lng, cell) VALUES (:id, 'r', 12.97, 77.59, 'tdr1v')")
                .param("id", id)
                .update();
        return id;
    }

    private UUID newOrder(String status, String paymentStatus, UUID riderId) {
        return insertOrder(status, paymentStatus, riderId, "100.00");
    }

    private UUID newOrderWithTotal(String total) {
        return insertOrder("PLACED", "UNPAID", null, total);
    }

    private UUID insertOrder(String status, String paymentStatus, UUID riderId, String total) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO orders(id, customer_id, restaurant_id, rider_id, status, payment_status, total,"
                        + " pickup_lat, pickup_lng, drop_lat, drop_lng, cell)"
                        + " VALUES (:id, :c, :r, :rider, :status, :pay, CAST(:total AS numeric),"
                        + " 12.97, 77.59, 12.98, 77.60, 'tdr1v')")
                .param("id", id)
                .param("c", newCustomer())
                .param("r", newRestaurant())
                .param("rider", riderId)
                .param("status", status)
                .param("pay", paymentStatus)
                .param("total", total)
                .update();
        return id;
    }

    private UUID newOffer(UUID orderId, UUID riderId, String status) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO offer(id, order_id, rider_id, status, expires_at)"
                        + " VALUES (:id, :o, :r, :s, now() + interval '30 seconds')")
                .param("id", id)
                .param("o", orderId)
                .param("r", riderId)
                .param("s", status)
                .update();
        return id;
    }

    private void newAssignment(UUID orderId, UUID riderId, UUID offerId, String status) {
        jdbc.sql("INSERT INTO assignment(order_id, rider_id, offer_id, status) VALUES (:o, :r, :f, :s)")
                .param("o", orderId)
                .param("r", riderId)
                .param("f", offerId)
                .param("s", status)
                .update();
    }

    private void newItem(UUID orderId, int quantity, String unitPrice) {
        jdbc.sql("INSERT INTO order_item(order_id, name, quantity, unit_price, line_total)"
                        + " VALUES (:o, 'x', :q, CAST(:p AS numeric), 0)")
                .param("o", orderId)
                .param("q", quantity)
                .param("p", unitPrice)
                .update();
    }
}
