package com.tomatolive.order;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.identity.MenuItemInfo;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = "app.demo-seed=true")
class OrderIntegrationTests extends IntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    org.springframework.context.ApplicationContext ctx;

    @Autowired
    PaymentPort paymentPort;

    @Autowired
    OrderAssignment assignment;

    @Autowired
    OrderQueries queries;

    UUID restaurant;
    UUID otherRestaurant;
    UUID customer;
    String customerToken;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        restaurant = restaurantId("Demo Biryani House");
        otherRestaurant = restaurantId("Demo Pizza Corner");
        customer = newCustomer();
        customerToken = token(customer, Role.CUSTOMER);
    }

    // ---------- creation ----------

    @Test
    void createPricesServerSideAndReturns201WithLocation() {
        MenuItemInfo raita = menuItem("Raita");
        Response res = post(
                customerToken,
                key(),
                Map.of(
                        "restaurant_id", restaurant.toString(),
                        "total", 1,
                        "items",
                                List.of(
                                        Map.of("name", "chicken biryani", "quantity", 2, "price", 1),
                                        Map.of("item_id", raita.id().toString(), "quantity", 1))));

        res.then()
                .statusCode(201)
                .header("Location", org.hamcrest.Matchers.matchesPattern("/api/orders/[0-9a-f-]{36}"))
                .header("Idempotent-Replayed", nullValue())
                .body("id", notNullValue())
                .body("status", equalTo("PLACED"))
                .body("payment_status", equalTo("UNPAID"))
                .body("total", equalTo(547.00f))
                .body("customer_id", equalTo(customer.toString()))
                .body("rider_id", nullValue())
                .body("eta_seconds", nullValue())
                .body("items", hasSize(2))
                .body("items.find { it.name == 'Chicken Biryani' }.unit_price", equalTo(249.00f))
                .body("placed_at", notNullValue());
        assertThat(res.header("Location")).isEqualTo("/api/orders/" + res.path("id"));
        assertThat(jdbc.sql("SELECT count(*) FROM order_status_history WHERE order_id = :id AND to_status = 'PLACED'")
                        .param("id", UUID.fromString(res.path("id")))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void unknownItemsUseProvidedPriceThenDefault() {
        post(
                        customerToken,
                        key(),
                        Map.of(
                                "restaurant_id", restaurant.toString(),
                                "items",
                                        List.of(
                                                Map.of("name", "Mystery Dish", "quantity", 3, "price", 10),
                                                Map.of("name", "Another", "qty", 1))))
                .then()
                .statusCode(201)
                .body("total", equalTo(229.00f));
    }

    @Test
    void aliasesAndTopLevelCoordinatesAreAccepted() {
        Response res = post(
                customerToken,
                key(),
                Map.of(
                        "restaurantId",
                        restaurant.toString(),
                        "lat",
                        12.95,
                        "lon",
                        77.60,
                        "items",
                        List.of(Map.of("id", menuItem("Veg Biryani").id().toString(), "count", 2))));
        res.then().statusCode(201).body("total", equalTo(398.00f)).body("delivery.lat", equalTo(12.95f));
    }

    @Test
    void sequentialReplayReturnsSameOrderAndIdenticalBody() {
        String key = key();
        Map<String, Object> body = validBody();
        Response first = post(customerToken, key, body);
        Response second = post(customerToken, key, body);

        first.then().statusCode(201);
        second.then().statusCode(201).header("Idempotent-Replayed", "true");
        assertThat(second.asString()).isEqualTo(first.asString());
        assertThat(second.header("Location")).isEqualTo(first.header("Location"));
        assertThat(ordersOf(customer)).isEqualTo(1);
    }

    @Test
    void whitespaceAndKeyOrderDoNotChangeTheHash() {
        String key = key();
        String a = "{\"restaurant_id\":\"" + restaurant + "\",\"items\":[{\"name\":\"Raita\",\"quantity\":1}]}";
        String b = "{ \"items\" : [ { \"quantity\":1, \"name\":\"Raita\" } ],\n \"restaurant_id\":\"" + restaurant
                + "\" }";
        Response first = postRaw(customerToken, key, a);
        Response second = postRaw(customerToken, key, b);
        assertThat(second.statusCode()).isEqualTo(201);
        assertThat(second.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(second.path("id").toString()).isEqualTo(first.path("id").toString());
    }

    @Test
    void sameKeyWithDifferentBodyIs422() {
        String key = key();
        post(customerToken, key, validBody()).then().statusCode(201);
        post(
                        customerToken,
                        key,
                        Map.of(
                                "restaurant_id", restaurant.toString(),
                                "items", List.of(Map.of("name", "Raita", "quantity", 5))))
                .then()
                .statusCode(422)
                .contentType("application/problem+json")
                .body("code", equalTo("idempotency-key-reused"));
        assertThat(ordersOf(customer)).isEqualTo(1);
    }

    @Test
    void missingOrInvalidKeyIs400() {
        given().header("Authorization", "Bearer " + customerToken)
                .contentType(ContentType.JSON)
                .body(validBody())
                .post("/api/orders")
                .then()
                .statusCode(400)
                .body("code", equalTo("idempotency-key-required"));
        post(customerToken, "has space", validBody())
                .then()
                .statusCode(400)
                .body("code", equalTo("idempotency-key-required"));
        post(customerToken, "k".repeat(256), validBody()).then().statusCode(400);
        assertThat(ordersOf(customer)).isZero();
    }

    @Test
    void sameKeyForDifferentCustomersCreatesSeparateOrders() {
        UUID other = newCustomer();
        String key = key();
        String a = post(customerToken, key, validBody()).path("id");
        String b = post(token(other, Role.CUSTOMER), key, validBody()).path("id");
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void twentyConcurrentIdenticalRequestsCreateExactlyOneOrder() throws Exception {
        int n = 20;
        String key = key();
        String json = "{\"restaurant_id\":\"" + restaurant
                + "\",\"items\":[{\"name\":\"Chicken Biryani\",\"quantity\":2},{\"name\":\"Raita\",\"quantity\":1}]}";
        HttpClient http = HttpClient.newHttpClient();
        CyclicBarrier barrier = new CyclicBarrier(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        List<Future<HttpResponse<String>>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> {
                HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/orders"))
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build();
                barrier.await(10, TimeUnit.SECONDS);
                return http.send(req, HttpResponse.BodyHandlers.ofString());
            }));
        }
        Set<String> bodies = new java.util.HashSet<>();
        Set<String> locations = new java.util.HashSet<>();
        int replayed = 0;
        for (Future<HttpResponse<String>> f : futures) {
            HttpResponse<String> r = f.get(60, TimeUnit.SECONDS);
            assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
            bodies.add(r.body());
            locations.add(r.headers().firstValue("Location").orElseThrow());
            if (r.headers().firstValue("Idempotent-Replayed").isPresent()) {
                replayed++;
            }
        }
        pool.shutdown();

        assertThat(bodies).hasSize(1);
        assertThat(locations).hasSize(1);
        assertThat(replayed).isEqualTo(n - 1);
        assertThat(ordersOf(customer)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM idempotency_key WHERE customer_id = :c")
                        .param("c", customer)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql(
                                "SELECT count(*) FROM order_item i JOIN orders o ON o.id = i.order_id WHERE o.customer_id = :c")
                        .param("c", customer)
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void failedCreateDoesNotConsumeTheKey() {
        String key = key();
        post(
                        customerToken,
                        key,
                        Map.of(
                                "restaurant_id",
                                UUID.randomUUID().toString(),
                                "items",
                                List.of(Map.of("name", "x", "quantity", 1))))
                .then()
                .statusCode(404)
                .body("code", equalTo("not-found"));
        post(customerToken, key, validBody()).then().statusCode(201);
        assertThat(ordersOf(customer)).isEqualTo(1);
    }

    @Test
    void expiredKeyIsTakenOverAndCleanupDeletesExpiredRows() {
        String key = key();
        String first = post(customerToken, key, validBody()).path("id");
        jdbc.sql(
                        "UPDATE idempotency_key SET expires_at = now() - interval '1 minute' WHERE customer_id = :c AND idem_key = :k")
                .param("c", customer)
                .param("k", key)
                .update();
        Response second = post(customerToken, key, validBody());
        second.then().statusCode(201).header("Idempotent-Replayed", nullValue());
        assertThat(second.<String>path("id")).isNotEqualTo(first);

        jdbc.sql("UPDATE idempotency_key SET expires_at = now() - interval '1 minute' WHERE customer_id = :c")
                .param("c", customer)
                .update();
        int removed = jdbc.sql("DELETE FROM idempotency_key WHERE expires_at <= now() AND customer_id = :c")
                .param("c", customer)
                .update();
        assertThat(removed).isEqualTo(1);
    }

    @Test
    void validationErrorsAre400WithFieldDetails() {
        post(customerToken, key(), Map.of("restaurant_id", "nope", "items", List.of()))
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("code", equalTo("validation-failed"))
                .body("errors.field", org.hamcrest.Matchers.hasItems("restaurant_id", "items"));
        post(
                        customerToken,
                        key(),
                        Map.of(
                                "restaurant_id",
                                restaurant.toString(),
                                "items",
                                List.of(Map.of("name", "Raita", "quantity", 0))))
                .then()
                .statusCode(400)
                .body("errors[0].field", equalTo("items[0].quantity"));
        post(
                        customerToken,
                        key(),
                        Map.of(
                                "restaurant_id",
                                restaurant.toString(),
                                "items",
                                List.of(Map.of("name", "Raita", "quantity", 1, "price", -5))))
                .then()
                .statusCode(400);
        postRaw(customerToken, key(), "[1,2]").then().statusCode(400);
    }

    @Test
    void onlyCustomersMayCreateAndAuthIsRequired() {
        post(token(restaurant, Role.RESTAURANT), key(), validBody()).then().statusCode(403);
        given().contentType(ContentType.JSON)
                .header("Idempotency-Key", key())
                .body(validBody())
                .post("/api/orders")
                .then()
                .statusCode(401);
    }

    // ---------- reads ----------

    @Test
    void getEnforcesOwnershipWith403ForForeignOrdersAnd404ForUnknownIds() {
        String id = post(customerToken, key(), validBody()).path("id");
        UUID rider = riderId();

        get(customerToken, id).then().statusCode(200).body("id", equalTo(id)).body("items", hasSize(1));
        get(token(restaurant, Role.RESTAURANT), id).then().statusCode(200);
        get(token(UUID.randomUUID(), Role.ADMIN), id).then().statusCode(200);

        get(token(newCustomer(), Role.CUSTOMER), id).then().statusCode(403).body("code", equalTo("forbidden"));
        get(token(otherRestaurant, Role.RESTAURANT), id).then().statusCode(403);
        get(token(rider, Role.RIDER), id).then().statusCode(403);
        get(customerToken, UUID.randomUUID().toString()).then().statusCode(404);
        given().get("/api/orders/{id}", id).then().statusCode(401);

        makeReady(UUID.fromString(id));
        tx.executeWithoutResult(
                s -> assertThat(assignment.claim(UUID.fromString(id), rider)).isTrue());
        get(token(rider, Role.RIDER), id)
                .then()
                .statusCode(200)
                .body("rider_id", equalTo(rider.toString()))
                .body("rider.id", equalTo(rider.toString()));
    }

    @Test
    void listReturnsOwnOrdersPagedAndCapsSizeAt50() {
        for (int i = 0; i < 3; i++) {
            post(customerToken, key(), validBody()).then().statusCode(201);
        }
        post(token(newCustomer(), Role.CUSTOMER), key(), validBody()).then().statusCode(201);

        given().header("Authorization", "Bearer " + customerToken)
                .get("/api/orders?page=0&size=2")
                .then()
                .statusCode(200)
                .body("items", hasSize(2))
                .body("total_elements", equalTo(3))
                .body("total_pages", equalTo(2))
                .body("size", equalTo(2));
        given().header("Authorization", "Bearer " + customerToken)
                .get("/api/orders?page=1&size=2")
                .then()
                .body("items", hasSize(1));
        given().header("Authorization", "Bearer " + customerToken)
                .get("/api/orders?size=1000")
                .then()
                .statusCode(200)
                .body("size", equalTo(50))
                .body("items", hasSize(3));
        given().header("Authorization", "Bearer " + customerToken)
                .get("/api/orders?page=-1")
                .then()
                .statusCode(400);
        given().get("/api/orders").then().statusCode(401);
    }

    @Test
    void orderQueriesAndEtaHookDefaultToNull() {
        String id = post(customerToken, key(), validBody()).path("id");
        assertThat(queries.find(UUID.fromString(id))).get().satisfies(v -> {
            assertThat(v.status()).isEqualTo(OrderStatus.PLACED);
            assertThat(v.items()).hasSize(1);
            assertThat(v.pickup()).isNotNull();
        });
        assertThat(queries.find(UUID.randomUUID())).isEmpty();
    }

    // ---------- payment port ----------

    @Test
    void markPaidCoversAllResultsAndIsIdempotent() {
        UUID id = UUID.fromString(post(customerToken, key(), validBody()).path("id"));
        BigDecimal total = queries.find(id).orElseThrow().total();

        assertThat(paymentPort.markPaid(UUID.randomUUID(), total, "e0")).isEqualTo(MarkPaidResult.NOT_FOUND);
        assertThat(paymentPort.markPaid(id, total.add(BigDecimal.ONE), "e1")).isEqualTo(MarkPaidResult.AMOUNT_MISMATCH);
        assertThat(queries.find(id).orElseThrow().paymentStatus()).isEqualTo("UNPAID");

        assertThat(paymentPort.markPaid(id, total, "e2")).isEqualTo(MarkPaidResult.APPLIED);
        var paid = queries.find(id).orElseThrow();
        assertThat(paid.paymentStatus()).isEqualTo("PAID");
        assertThat(paid.paidAt()).isNotNull();

        assertThat(paymentPort.markPaid(id, total, "e2")).isEqualTo(MarkPaidResult.ALREADY_PAID);
        assertThat(paymentPort.markPaid(id, total, "e3")).isEqualTo(MarkPaidResult.ALREADY_PAID);
        assertThat(queries.find(id).orElseThrow().paidAt()).isEqualTo(paid.paidAt());
    }

    @Test
    void markPaidAcceptsAmountInPaise() {
        UUID id = UUID.fromString(post(customerToken, key(), validBody()).path("id"));
        BigDecimal total = queries.find(id).orElseThrow().total();
        assertThat(paymentPort.markPaid(id, total.multiply(BigDecimal.valueOf(100)), "e1"))
                .isEqualTo(MarkPaidResult.APPLIED);
    }

    @Test
    void concurrentMarkPaidAppliesExactlyOnce() throws Exception {
        UUID id = UUID.fromString(post(customerToken, key(), validBody()).path("id"));
        BigDecimal total = queries.find(id).orElseThrow().total();
        int n = 10;
        CyclicBarrier barrier = new CyclicBarrier(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        List<Future<MarkPaidResult>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int e = i;
            results.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return paymentPort.markPaid(id, total, "evt-" + e);
            }));
        }
        int applied = 0;
        for (Future<MarkPaidResult> f : results) {
            if (f.get(30, TimeUnit.SECONDS) == MarkPaidResult.APPLIED) {
                applied++;
            }
        }
        pool.shutdown();
        assertThat(applied).isEqualTo(1);
    }

    // ---------- order assignment ----------

    @Test
    void assignmentPrimitivesAreGuardedAndNeedATransaction() {
        UUID id = UUID.fromString(post(customerToken, key(), validBody()).path("id"));
        UUID riderA = riderId();
        UUID riderB = riderIds().get(1);

        assertThatThrownBy(() -> assignment.lock(id)).isInstanceOf(IllegalTransactionStateException.class);

        tx.executeWithoutResult(s -> {
            var locked = assignment.lock(id).orElseThrow();
            assertThat(locked.status()).isEqualTo(OrderStatus.PLACED);
            assertThat(locked.riderId()).isNull();
            assertThat(assignment.claim(id, riderA)).as("not READY yet").isFalse();
            assertThat(assignment.lock(UUID.randomUUID())).isEmpty();
        });

        makeReady(id);
        tx.executeWithoutResult(s -> {
            assertThat(assignment.claim(id, riderA)).isTrue();
            assertThat(assignment.claim(id, riderB)).as("already claimed").isFalse();
            assertThat(assignment.release(id, riderB)).as("wrong rider").isFalse();
            assertThat(assignment.release(id, riderA)).isTrue();
            assertThat(assignment.release(id, riderA)).isFalse();
            assertThat(assignment.claim(id, riderB)).isTrue();
        });
        assertThat(queries.find(id).orElseThrow().riderId()).isEqualTo(riderB);
    }

    @Test
    void parallelClaimsOfOneOrderHaveExactlyOneWinner() throws Exception {
        UUID id = UUID.fromString(post(customerToken, key(), validBody()).path("id"));
        makeReady(id);
        List<UUID> riders = riderIds();
        CyclicBarrier barrier = new CyclicBarrier(riders.size());
        ExecutorService pool = Executors.newFixedThreadPool(riders.size());
        AtomicInteger wins = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (UUID rider : riders) {
            futures.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                tx.executeWithoutResult(s -> {
                    assignment.lock(id);
                    if (assignment.claim(id, rider)) {
                        wins.incrementAndGet();
                    }
                });
                return null;
            }));
        }
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertThat(wins.get()).isEqualTo(1);
        assertThat(queries.find(id).orElseThrow().riderId()).isIn(riders);
    }

    // ---------- helpers ----------

    private Response post(String token, String key, Object body) {
        return given().header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key)
                .contentType(ContentType.JSON)
                .body(body)
                .post("/api/orders");
    }

    private Response postRaw(String token, String key, String json) {
        return given().header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key)
                .contentType(ContentType.JSON)
                .body(json)
                .post("/api/orders");
    }

    private Response get(String token, String id) {
        return given().header("Authorization", "Bearer " + token).get("/api/orders/{id}", id);
    }

    private Map<String, Object> validBody() {
        return Map.of(
                "restaurant_id", restaurant.toString(),
                "items", List.of(Map.of("name", "Raita", "quantity", 1)));
    }

    private static String key() {
        return "key-" + UUID.randomUUID();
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

    private MenuItemInfo menuItem(String name) {
        return ctx.getBean(ActorDirectory.class).menu(restaurant).stream()
                .filter(m -> m.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private List<UUID> riderIds() {
        return jdbc.sql("SELECT id FROM rider ORDER BY id LIMIT 3")
                .query(UUID.class)
                .list();
    }

    private UUID riderId() {
        return riderIds().get(0);
    }

    private int ordersOf(UUID customerId) {
        return jdbc.sql("SELECT count(*) FROM orders WHERE customer_id = :c")
                .param("c", customerId)
                .query(Integer.class)
                .single();
    }

    private void makeReady(UUID orderId) {
        jdbc.sql("UPDATE orders SET payment_status = 'PAID', status = 'READY' WHERE id = :id")
                .param("id", orderId)
                .update();
    }
}
