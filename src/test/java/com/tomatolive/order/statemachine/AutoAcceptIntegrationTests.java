package com.tomatolive.order.statemachine;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.order.OrderQueries;
import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.PaymentPort;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = {"app.demo-seed=true", "app.webhook.auto-accept-on-payment=true"})
class AutoAcceptIntegrationTests extends IntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationContext ctx;

    @Autowired
    PaymentPort payments;

    @Autowired
    OrderQueries queries;

    @Test
    void paymentAcceptsAPlacedOrderAsSystemButNeverAResurrectedCancelledOne() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        UUID restaurant = jdbc.sql("SELECT id FROM restaurant WHERE name = 'Demo Biryani House'")
                .query(UUID.class)
                .single();
        UUID customer = tx.execute(
                        s -> ctx.getBean(ActorProvisioning.class).createCustomers(List.of(new GeoPoint(12.93, 77.62))))
                .get(0);
        String token = ctx.getBean(TokenIssuer.class).issue(customer, Role.CUSTOMER);

        UUID paidOrder = place(token, restaurant);
        var total = queries.find(paidOrder).orElseThrow().total();
        payments.markPaid(paidOrder, total, "e1");
        var accepted = queries.find(paidOrder).orElseThrow();
        assertThat(accepted.status()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(accepted.acceptedAt()).isNotNull();
        assertThat(accepted.promisedAt()).isNotNull();
        assertThat(jdbc.sql(
                                "SELECT actor_role FROM order_status_history WHERE order_id = :id AND to_status = 'ACCEPTED'")
                        .param("id", paidOrder)
                        .query(String.class)
                        .single())
                .isEqualTo("SYSTEM");

        UUID cancelled = place(token, restaurant);
        given().header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(Map.of("status", "CANCELLED"))
                .post("/api/orders/{id}/status", cancelled)
                .then()
                .statusCode(200);
        payments.markPaid(cancelled, queries.find(cancelled).orElseThrow().total(), "e2");
        assertThat(queries.find(cancelled).orElseThrow().status()).isEqualTo(OrderStatus.CANCELLED);
    }

    private UUID place(String token, UUID restaurant) {
        return UUID.fromString(given().header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "restaurant_id", restaurant.toString(),
                        "items", List.of(Map.of("name", "Raita", "quantity", 1))))
                .post("/api/orders")
                .then()
                .statusCode(201)
                .extract()
                .path("id"));
    }
}
