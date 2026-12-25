package com.tomatolive.payment.internal;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = {"app.demo-seed=true", "app.demo.customer-pay=true"})
class CustomerPayIntegrationTests extends IntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationContext ctx;

    String customerToken;
    String otherCustomerToken;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        List<UUID> ids = tx.execute(s -> ctx.getBean(ActorProvisioning.class)
                .createCustomers(List.of(new GeoPoint(12.93, 77.62), new GeoPoint(12.94, 77.63))));
        TokenIssuer issuer = ctx.getBean(TokenIssuer.class);
        customerToken = issuer.issue(ids.get(0), Role.CUSTOMER);
        otherCustomerToken = issuer.issue(ids.get(1), Role.CUSTOMER);
    }

    UUID placeOrder() {
        UUID restaurant = jdbc.sql("SELECT id FROM restaurant WHERE name = 'Demo Biryani House'")
                .query(UUID.class)
                .single();
        return UUID.fromString(given().header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "restaurant_id",
                        restaurant.toString(),
                        "items",
                        List.of(Map.of("name", "chicken biryani", "quantity", 1))))
                .post("/api/orders")
                .then()
                .statusCode(201)
                .extract()
                .path("id"));
    }

    String paymentStatus(UUID order) {
        return jdbc.sql("SELECT payment_status FROM orders WHERE id = :id")
                .param("id", order)
                .query(String.class)
                .single();
    }

    @Test
    void ownerPaysAndASecondCallIsIdempotent() {
        UUID order = placeOrder();
        assertThat(paymentStatus(order)).isEqualTo("UNPAID");
        given().header("Authorization", "Bearer " + customerToken)
                .post("/api/orders/{id}/pay", order)
                .then()
                .statusCode(200)
                .body("result", equalTo("APPLIED"))
                .body("order_id", equalTo(order.toString()));
        assertThat(paymentStatus(order)).isEqualTo("PAID");
        given().header("Authorization", "Bearer " + customerToken)
                .post("/api/orders/{id}/pay", order)
                .then()
                .statusCode(200)
                .body("result", equalTo("ALREADY_PAID"));
        assertThat(jdbc.sql("SELECT count(*) FROM payment_event WHERE result = 'APPLIED' AND order_id = :id")
                        .param("id", order)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    @Test
    void anotherCustomerAndOtherRolesAreForbidden() {
        UUID order = placeOrder();
        given().header("Authorization", "Bearer " + otherCustomerToken)
                .post("/api/orders/{id}/pay", order)
                .then()
                .statusCode(403);
        TokenIssuer issuer = ctx.getBean(TokenIssuer.class);
        for (Role role : List.of(Role.RESTAURANT, Role.RIDER, Role.ADMIN)) {
            given().header("Authorization", "Bearer " + issuer.issue(UUID.randomUUID(), role))
                    .post("/api/orders/{id}/pay", order)
                    .then()
                    .statusCode(403);
        }
        assertThat(paymentStatus(order)).isEqualTo("UNPAID");
    }

    @Test
    void cancelledOrderIs409AndStaysUnpaid() {
        UUID order = placeOrder();
        given().header("Authorization", "Bearer " + customerToken)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "CANCELLED"))
                .post("/api/orders/{id}/status", order)
                .then()
                .statusCode(200);
        given().header("Authorization", "Bearer " + customerToken)
                .post("/api/orders/{id}/pay", order)
                .then()
                .statusCode(409);
        assertThat(paymentStatus(order)).isEqualTo("UNPAID");
    }

    @Test
    void unknownOrderIs404AndNoTokenIs401() {
        given().header("Authorization", "Bearer " + customerToken)
                .post("/api/orders/{id}/pay", UUID.randomUUID())
                .then()
                .statusCode(404);
        given().post("/api/orders/{id}/pay", UUID.randomUUID()).then().statusCode(401);
    }
}
