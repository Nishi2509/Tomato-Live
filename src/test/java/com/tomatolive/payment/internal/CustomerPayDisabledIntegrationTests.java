package com.tomatolive.payment.internal;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** Default configuration: DEMO_CUSTOMER_PAY is off, so the route must not exist. */
@TestPropertySource(properties = "app.demo-seed=true")
class CustomerPayDisabledIntegrationTests extends IntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationContext ctx;

    @Test
    void flagOffAnswers404AndPaysNothing() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        UUID customer = tx.execute(
                        s -> ctx.getBean(ActorProvisioning.class).createCustomers(List.of(new GeoPoint(12.93, 77.62))))
                .get(0);
        String token = ctx.getBean(TokenIssuer.class).issue(customer, Role.CUSTOMER);
        UUID restaurant = jdbc.sql("SELECT id FROM restaurant WHERE name = 'Demo Biryani House'")
                .query(UUID.class)
                .single();
        UUID order = UUID.fromString(given().header("Authorization", "Bearer " + token)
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
        given().header("Authorization", "Bearer " + token)
                .post("/api/orders/{id}/pay", order)
                .then()
                .statusCode(404);
        assertThat(jdbc.sql("SELECT payment_status FROM orders WHERE id = :id")
                        .param("id", order)
                        .query(String.class)
                        .single())
                .isEqualTo("UNPAID");
    }
}
