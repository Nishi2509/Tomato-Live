package com.tomatolive.order.statemachine;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.order.MarkPaidResult;
import com.tomatolive.order.OrderQueries;
import com.tomatolive.order.PaymentPort;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = "app.demo-seed=true")
class OrderStatusIntegrationTests extends IntegrationTest {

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

    UUID restaurant;
    UUID otherRestaurant;
    UUID customer;
    UUID admin = UUID.randomUUID();
    String customerToken;
    String restaurantToken;
    String adminToken;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        restaurant = restaurantId("Demo Biryani House");
        otherRestaurant = restaurantId("Demo Pizza Corner");
        customer = newCustomer();
        customerToken = token(customer, Role.CUSTOMER);
        restaurantToken = token(restaurant, Role.RESTAURANT);
        adminToken = token(admin, Role.ADMIN);
    }

    @Test
    void fullHappyPathSetsTimestampsAndWritesHistory() {
        String id = placeOrder();

        status(restaurantToken, id, "ACCEPTED", null, null)
                .then()
                .statusCode(409)
                .body("code", equalTo("payment-required"));
        assertThat(statusOf(id)).isEqualTo("PLACED");

        pay(id);
        Response accepted = status(restaurantToken, id, "accepted", null, 20);
        accepted.then()
                .statusCode(200)
                .contentType("application/json")
                .body("id", equalTo(id))
                .body("status", equalTo("ACCEPTED"))
                .body("total", notNullValue())
                .body("prep_minutes", equalTo(20))
                .body("accepted_at", notNullValue())
                .body("promised_at", notNullValue());
        Instant acceptedAt = Instant.parse(accepted.path("accepted_at"));
        Instant promisedAt = Instant.parse(accepted.path("promised_at"));
        assertThat(java.time.Duration.between(acceptedAt, promisedAt)).hasMinutes(45);

        status(restaurantToken, id, "READY", null, null).then().statusCode(200).body("ready_at", notNullValue());

        UUID rider = UUID.fromString(
                jdbc.sql("SELECT id FROM rider LIMIT 1").query(String.class).single());
        assignRider(id, rider);
        String riderToken = token(rider, Role.RIDER);
        status(riderToken, id, "PICKED_UP", null, null).then().statusCode(200).body("picked_up_at", notNullValue());
        status(riderToken, id, "DELIVERED", null, null)
                .then()
                .statusCode(200)
                .body("status", equalTo("DELIVERED"))
                .body("delivered_at", notNullValue())
                .body("refund_needed", equalTo(false));

        assertThat(history(id)).containsExactly("PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED");
        // the same shape as GET
        given().header("Authorization", "Bearer " + customerToken)
                .get("/api/orders/{id}", id)
                .then()
                .statusCode(200)
                .body("status", equalTo("DELIVERED"));
    }

    @Test
    void acceptWithoutPrepUsesRestaurantDefault() {
        String id = placeOrder();
        pay(id);
        int def = jdbc.sql("SELECT default_prep_minutes FROM restaurant WHERE id = :id")
                .param("id", restaurant)
                .query(Integer.class)
                .single();
        status(restaurantToken, id, "ACCEPTED", null, null)
                .then()
                .statusCode(200)
                .body("prep_minutes", equalTo(def));
    }

    @Test
    void illegalTransitionsAre409AndLeaveStateUnchanged() {
        String id = placeOrder();
        pay(id);
        for (String target : List.of("READY", "PICKED_UP", "DELIVERED", "PLACED")) {
            status(adminToken, id, target, null, null)
                    .then()
                    .statusCode(409)
                    .contentType("application/problem+json")
                    .body("code", equalTo("illegal-transition"));
        }
        assertThat(statusOf(id)).isEqualTo("PLACED");

        status(restaurantToken, id, "ACCEPTED", null, null).then().statusCode(200);
        status(restaurantToken, id, "ACCEPTED", null, null)
                .then()
                .statusCode(409)
                .body("code", equalTo("illegal-transition"));
        status(adminToken, id, "PLACED", null, null).then().statusCode(409);
        assertThat(statusOf(id)).isEqualTo("ACCEPTED");
        assertThat(history(id)).containsExactly("PLACED", "ACCEPTED");
    }

    @Test
    void invalidRequestsAre400() {
        String id = placeOrder();
        status(restaurantToken, id, "TELEPORTED", null, null)
                .then()
                .statusCode(400)
                .body("code", equalTo("validation-failed"));
        given().header("Authorization", "Bearer " + restaurantToken)
                .contentType(ContentType.JSON)
                .body("{}")
                .post("/api/orders/{id}/status", id)
                .then()
                .statusCode(400);
        status(restaurantToken, id, "ACCEPTED", null, 9999).then().statusCode(400);
        given().contentType(ContentType.JSON)
                .body("{\"status\":\"ACCEPTED\"}")
                .post("/api/orders/{id}/status", id)
                .then()
                .statusCode(401);
    }

    @Test
    void cancellationRulesPerRole() {
        // customer: own PLACED only
        String a = placeOrder();
        status(customerToken, a, "cancelled", "changed my mind", null)
                .then()
                .statusCode(200)
                .body("status", equalTo("CANCELLED"))
                .body("cancel_reason", equalTo("changed my mind"))
                .body("cancelled_at", notNullValue());
        status(adminToken, a, "ACCEPTED", null, null).then().statusCode(409);
        status(adminToken, a, "CANCELLED", null, null).then().statusCode(409);

        String b = placeOrder();
        pay(b);
        status(restaurantToken, b, "ACCEPTED", null, null).then().statusCode(200);
        status(customerToken, b, "CANCELLED", null, null).then().statusCode(403).body("code", equalTo("forbidden"));
        status(restaurantToken, b, "READY", null, null).then().statusCode(200);
        status(restaurantToken, b, "CANCELLED", null, null).then().statusCode(403);
        status(customerToken, b, "CANCELLED", null, null).then().statusCode(403);
        status(adminToken, b, "CANCELLED", "kitchen fire", null)
                .then()
                .statusCode(200)
                .body("status", equalTo("CANCELLED"))
                .body("refund_needed", equalTo(true));

        // restaurant: PLACED and ACCEPTED
        String c = placeOrder();
        status(restaurantToken, c, "CANCELLED", null, null)
                .then()
                .statusCode(200)
                .body("cancel_reason", nullValue());
        String d = placeOrder();
        pay(d);
        status(restaurantToken, d, "ACCEPTED", null, null).then().statusCode(200);
        status(restaurantToken, d, "CANCELLED", null, null).then().statusCode(200);
    }

    @Test
    void actorsWhoCannotSeeTheOrderGet403UnknownIdsGet404() {
        String id = placeOrder();
        pay(id);
        String otherCustomer = token(newCustomer(), Role.CUSTOMER);
        String otherRestaurantToken = token(otherRestaurant, Role.RESTAURANT);
        status(otherCustomer, id, "CANCELLED", null, null).then().statusCode(403);
        status(otherRestaurantToken, id, "ACCEPTED", null, null).then().statusCode(403);
        status(customerToken, id, "ACCEPTED", null, null).then().statusCode(403);
        status(restaurantToken, UUID.randomUUID().toString(), "ACCEPTED", null, null)
                .then()
                .statusCode(404);
        assertThat(statusOf(id)).isEqualTo("PLACED");

        status(restaurantToken, id, "ACCEPTED", null, null).then().statusCode(200);
        status(restaurantToken, id, "READY", null, null).then().statusCode(200);
        UUID rider = UUID.fromString(
                jdbc.sql("SELECT id FROM rider LIMIT 1").query(String.class).single());
        UUID otherRider = UUID.fromString(jdbc.sql("SELECT id FROM rider OFFSET 1 LIMIT 1")
                .query(String.class)
                .single());
        assignRider(id, rider);
        status(token(otherRider, Role.RIDER), id, "PICKED_UP", null, null)
                .then()
                .statusCode(403);
        status(restaurantToken, id, "PICKED_UP", null, null).then().statusCode(403);
        status(token(rider, Role.RIDER), id, "CANCELLED", null, null).then().statusCode(403);
    }

    @Test
    void adminCannotPickUpWithoutARider() {
        String id = placeOrder();
        pay(id);
        status(restaurantToken, id, "ACCEPTED", null, null).then().statusCode(200);
        status(restaurantToken, id, "READY", null, null).then().statusCode(200);
        status(adminToken, id, "PICKED_UP", null, null)
                .then()
                .statusCode(409)
                .body("code", equalTo("illegal-transition"));
        assertThat(statusOf(id)).isEqualTo("READY");
    }

    @Test
    void paymentAfterCancelIsRecordedWithRefundFlag() {
        String id = placeOrder();
        status(customerToken, id, "CANCELLED", null, null).then().statusCode(200);
        pay(id);
        given().header("Authorization", "Bearer " + customerToken)
                .get("/api/orders/{id}", id)
                .then()
                .body("status", equalTo("CANCELLED"))
                .body("payment_status", equalTo("PAID"))
                .body("refund_needed", equalTo(true));
        assertThat(jdbc.sql(
                                "SELECT count(*) FROM order_status_history WHERE order_id = :id AND note LIKE 'paid-after-cancel%'")
                        .param("id", UUID.fromString(id))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        status(restaurantToken, id, "ACCEPTED", null, null).then().statusCode(409);
    }

    @Test
    void tenConcurrentConflictingTransitionsHaveExactlyOneWinner() throws Exception {
        String id = placeOrder();
        pay(id);
        status(restaurantToken, id, "ACCEPTED", null, null).then().statusCode(200);

        int n = 10;
        CyclicBarrier barrier = new CyclicBarrier(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        List<Future<Response>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            // half race ACCEPTED -> READY, half race ACCEPTED -> CANCELLED
            boolean cancel = i % 2 == 0;
            futures.add(pool.submit(() -> {
                barrier.await();
                return cancel
                        ? status(adminToken, id, "CANCELLED", "race", null)
                        : status(restaurantToken, id, "READY", null, null);
            }));
        }
        int ok = 0;
        int conflict = 0;
        List<Integer> codes = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        for (Future<Response> f : futures) {
            Response response = f.get(30, TimeUnit.SECONDS);
            int code = response.statusCode();
            codes.add(code);
            if (code >= 500) {
                bodies.add(response.asString());
            }
            if (code == 200) {
                ok++;
            } else if (code == 409) {
                conflict++;
            }
        }
        pool.shutdown();
        assertThat(codes).as("no 5xx; all status codes; 5xx bodies: %s", bodies).allMatch(c -> c < 500);
        assertThat(ok).as("200s among %s", codes).isEqualTo(1);
        assertThat(conflict).as("409s among %s", codes).isEqualTo(n - 1);
        assertThat(history(id)).hasSize(3); // PLACED, ACCEPTED, and exactly one change away from ACCEPTED
        String finalStatus = statusOf(id);
        assertThat(finalStatus).isIn("READY", "CANCELLED");
        assertThat(history(id).get(2)).isEqualTo(finalStatus);
    }

    @Test
    void statusChangedEventIsPublishedInsideTheTransaction() {
        String id = placeOrder();
        pay(id);
        status(restaurantToken, id, "ACCEPTED", null, null).then().statusCode(200);
        var events = ctx.getBean(EventRecorder.class);
        assertThat(events.seen).anySatisfy(e -> {
            assertThat(e.orderId().toString()).isEqualTo(id);
            assertThat(e.to().name()).isEqualTo("ACCEPTED");
        });
        assertThat(events.inTransaction).isNotEmpty().allMatch(b -> b);
    }

    // ---------- helpers ----------

    private String placeOrder() {
        return given().header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", "k-" + UUID.randomUUID())
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "restaurant_id", restaurant.toString(),
                        "items", List.of(Map.of("name", "Raita", "quantity", 1))))
                .post("/api/orders")
                .then()
                .statusCode(201)
                .extract()
                .path("id");
    }

    private void pay(String id) {
        UUID oid = UUID.fromString(id);
        var total = queries.find(oid).orElseThrow().total();
        assertThat(payments.markPaid(oid, total, "evt-" + UUID.randomUUID())).isEqualTo(MarkPaidResult.APPLIED);
    }

    private Response status(String token, String id, String status, String reason, Integer prep) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("status", status);
        if (reason != null) {
            body.put("reason", reason);
        }
        if (prep != null) {
            body.put("prep_minutes", prep);
        }
        return given().header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(body)
                .post("/api/orders/{id}/status", id);
    }

    private String statusOf(String id) {
        return given().header("Authorization", "Bearer " + adminToken)
                .get("/api/orders/{id}", id)
                .then()
                .statusCode(200)
                .extract()
                .path("status");
    }

    private List<String> history(String id) {
        return jdbc.sql(
                        "SELECT to_status FROM order_status_history WHERE order_id = :id AND (from_status IS NULL OR from_status <> to_status) ORDER BY id")
                .param("id", UUID.fromString(id))
                .query(String.class)
                .list();
    }

    private void assignRider(String orderId, UUID rider) {
        jdbc.sql("UPDATE orders SET rider_id = :r WHERE id = :id")
                .param("r", rider)
                .param("id", UUID.fromString(orderId))
                .update();
    }

    private String token(UUID id, Role role) {
        return ctx.getBean(TokenIssuer.class).issue(id, role);
    }

    private UUID newCustomer() {
        return tx.execute(
                        s -> ctx.getBean(ActorProvisioning.class).createCustomers(List.of(new GeoPoint(12.93, 77.62))))
                .get(0);
    }

    private UUID restaurantId(String name) {
        return jdbc.sql("SELECT id FROM restaurant WHERE name = :n")
                .param("n", name)
                .query(UUID.class)
                .single();
    }
}
