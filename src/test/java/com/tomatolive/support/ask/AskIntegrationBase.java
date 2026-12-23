package com.tomatolive.support.ask;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.rider.RiderProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.specification.RequestSpecification;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Real Postgres and Redis. Every test gets a fresh customer, so the per-user rate limit never leaks between tests. */
abstract class AskIntegrationBase extends IntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext ctx;

    UUID customer;
    UUID restaurant;
    UUID rider;

    @BeforeEach
    void seedActors() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        for (String table : List.of(
                "delay_classification",
                "assignment",
                "offer",
                "dispatch_job",
                "order_status_history",
                "order_item",
                "idempotency_key",
                "orders",
                "rider_location_sample",
                "rider")) {
            jdbc.sql("DELETE FROM " + table).update();
        }
        customer = newCustomer();
        restaurant = ctx.getBean(ActorProvisioning.class)
                .createRestaurants(List.of(new GeoPoint(12.9716, 77.5946)))
                .get(0);
        List<UUID> riderUsers = ctx.getBean(ActorProvisioning.class).createRiderUsers(1);
        ctx.getBean(RiderProvisioning.class).createRiders(riderUsers, 2);
        rider = riderUsers.get(0);
    }

    UUID newCustomer() {
        return ctx.getBean(ActorProvisioning.class)
                .createCustomers(List.of(new GeoPoint(12.98, 77.60)))
                .get(0);
    }

    RequestSpecification as(UUID actor, Role role) {
        return RestAssured.given()
                .header(
                        "Authorization",
                        "Bearer " + ctx.getBean(TokenIssuer.class).issue(actor, role))
                .contentType("application/json");
    }

    RequestSpecification asCustomer() {
        return as(customer, Role.CUSTOMER);
    }

    UUID order(UUID owner, String status, String payment, int placedMinAgo, Integer promisedMinFromNow, UUID riderId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO orders (id, customer_id, restaurant_id, rider_id, status, payment_status, total,
                                    pickup_lat, pickup_lng, drop_lat, drop_lng, cell, prep_minutes,
                                    placed_at, paid_at, accepted_at, ready_at, promised_at)
                VALUES (:id, :c, :r, :rider, :status, :pay, 250, 12.97, 77.59, 12.99, 77.61, 'cell', 15,
                        now() - make_interval(mins => :placed),
                        CASE WHEN :pay = 'PAID' THEN now() - make_interval(mins => :placed) END,
                        CASE WHEN :status <> 'PLACED' THEN now() - make_interval(mins => :placed) END,
                        CASE WHEN :status IN ('READY', 'PICKED_UP') THEN now() - make_interval(mins => :placed - 1) END,
                        CASE WHEN CAST(:promised AS integer) IS NULL THEN NULL
                             ELSE now() + make_interval(mins => CAST(:promised AS integer)) END)
                """)
                .param("id", id)
                .param("c", owner)
                .param("r", restaurant)
                .param("rider", riderId, java.sql.Types.OTHER)
                .param("status", status)
                .param("pay", payment)
                .param("placed", placedMinAgo)
                .param("promised", promisedMinFromNow, java.sql.Types.INTEGER)
                .update();
        return id;
    }

    void expiredOffer(UUID orderId, int attempt) {
        jdbc.sql("""
                INSERT INTO offer (order_id, rider_id, status, attempt_no, surge_level, created_at, expires_at)
                VALUES (:o, :r, 'EXPIRED', :n, 'NORMAL', now() - make_interval(mins => 4 - :n), now() - make_interval(mins => 3 - :n))
                """).param("o", orderId).param("r", rider).param("n", attempt).update();
    }
}
