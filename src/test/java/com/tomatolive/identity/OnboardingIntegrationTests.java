package com.tomatolive.identity;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.http.Method;
import io.restassured.response.ValidatableResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** Self-registration, approval gates, admin user lists and admin-added riders (REQ-023..025). */
@TestPropertySource(properties = {"app.demo-seed=true", "app.rate-limit.enabled=false"})
class OnboardingIntegrationTests extends IntegrationTest {

    private static final String DEMO_PASSWORD = "Demo@12345";
    private static final String PASSWORD = "Passw0rd!x";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
    }

    private record Account(UUID id, String email, String token) {}

    private static String tag() {
        return "t036" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static Map<String, Object> riderBody(String name) {
        return new HashMap<>(Map.of("email", tag() + "@example.com", "password", PASSWORD, "name", name));
    }

    private static Map<String, Object> restaurantBody(String name) {
        Map<String, Object> body = riderBody(name);
        body.put("lat", 12.9352);
        body.put("lng", 77.6245);
        return body;
    }

    private static ValidatableResponse call(Method method, String token, Object body, String path, Object... args) {
        var req = given().contentType(ContentType.JSON);
        if (token != null) {
            req = req.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            req = req.body(body);
        }
        return req.request(method, path, args).then();
    }

    private static Account apply(String kind, Map<String, Object> body) {
        var res = call(Method.POST, null, body, "/api/auth/register/{kind}", kind)
                .statusCode(201)
                .body("token_type", equalTo("Bearer"))
                .body("role", equalTo(kind.toUpperCase()))
                .body("expires_in", notNullValue())
                .extract();
        return new Account(UUID.fromString(res.path("actor_id")), (String) body.get("email"), res.path("access_token"));
    }

    private static String login(String email, String password) {
        return call(Method.POST, null, Map.of("email", email, "password", password), "/api/auth/login")
                .statusCode(200)
                .extract()
                .path("access_token");
    }

    private static String demo(String who) {
        return login(who + "@tomato.test", DEMO_PASSWORD);
    }

    private static String admin() {
        return demo("admin");
    }

    private static ValidatableResponse me(String token) {
        return call(Method.GET, token, null, "/api/auth/me").statusCode(200);
    }

    private static ValidatableResponse users(String query) {
        return call(Method.GET, admin(), null, "/api/admin/users?" + query).statusCode(200);
    }

    private static ValidatableResponse approve(UUID id) {
        return call(Method.POST, admin(), null, "/api/admin/approvals/{id}/approve", id);
    }

    private static ValidatableResponse reject(UUID id, Object body) {
        return call(Method.POST, admin(), body, "/api/admin/approvals/{id}/reject", id);
    }

    private int countByEmail(Object email) {
        return jdbc.sql("SELECT count(*) FROM app_user WHERE email = :e")
                .param("e", email)
                .query(Integer.class)
                .single();
    }

    // ---- registration

    @Test
    void registeredRestaurantAndRiderArePendingAndMeSaysSo() {
        Account r = apply("restaurant", restaurantBody("New Kitchen"));
        me(r.token())
                .body("approval_status", equalTo("PENDING"))
                .body("rejection_reason", nullValue())
                .body("display_name", equalTo("New Kitchen"));
        login(r.email(), PASSWORD);

        Map<String, Object> body = riderBody("New Rider");
        body.put("phone", "+919876543210");
        body.put("approval_status", "APPROVED");
        Account rider = apply("rider", body);
        me(rider.token()).body("approval_status", equalTo("PENDING"));
        var row = jdbc.sql("SELECT approval_status, phone, capacity FROM rider WHERE id = :id")
                .param("id", rider.id())
                .query((rs, n) -> rs.getString(1) + " " + rs.getString(2) + " " + rs.getInt(3))
                .single();
        assertThat(row).isEqualTo("PENDING +919876543210 2");

        // blank phone counts as absent
        Map<String, Object> blank = riderBody("No Phone");
        blank.put("phone", "");
        apply("rider", blank);

        for (String who : List.of("admin", "customer1")) {
            me(demo(who))
                    .body("$", hasKey("approval_status"))
                    .body("approval_status", nullValue())
                    .body("rejection_reason", nullValue());
        }
        for (String who : List.of("restaurant1", "rider1")) {
            me(demo(who)).body("approval_status", equalTo("APPROVED"));
        }
    }

    @Test
    void registrationRejectsDuplicatesAndBadInput() {
        for (String kind : List.of("restaurant", "rider")) {
            Map<String, Object> dup = restaurantBody("Dup");
            dup.put("email", "CUSTOMER1@tomato.test");
            call(Method.POST, null, dup, "/api/auth/register/{kind}", kind)
                    .statusCode(409)
                    .body("code", equalTo("conflict"));

            Object[][] bad = {{"email", "nope"}, {"password", "weakpass"}, {"name", " "}};
            for (Object[] kv : bad) {
                Map<String, Object> body = restaurantBody("Bad");
                body.put((String) kv[0], kv[1]);
                call(Method.POST, null, body, "/api/auth/register/{kind}", kind)
                        .statusCode(400)
                        .body("code", equalTo("validation-failed"))
                        .body("errors.field", hasItem((String) kv[0]));
            }
        }
        for (Object[] kv : new Object[][] {
            {"lat", 85.06}, {"lat", null}, {"lng", 181}, {"default_prep_minutes", 0}, {"default_prep_minutes", 121}
        }) {
            Map<String, Object> body = restaurantBody("Bad");
            body.put((String) kv[0], kv[1]);
            call(Method.POST, null, body, "/api/auth/register/restaurant")
                    .statusCode(400)
                    .body("errors.field", hasItem((String) kv[0]));
            assertThat(countByEmail(body.get("email"))).isZero();
        }
        for (String phone : List.of("123456", "1234567890123456", "98765-43210", "abcdefgh", "++9198765432")) {
            Map<String, Object> body = riderBody("Bad");
            body.put("phone", phone);
            call(Method.POST, null, body, "/api/auth/register/rider")
                    .statusCode(400)
                    .body("errors.field", hasItem("phone"));
            assertThat(countByEmail(body.get("email"))).isZero();
        }
    }

    @Test
    void nulCharactersAreAFieldErrorEverywhereSomethingIsCreated() {
        String nul = "Bad\u0000Name";
        String admin = admin();
        Map<String, Object> customer = riderBody(nul);
        Map<String, Object> restaurant = restaurantBody(nul);
        Map<String, Object> rider = riderBody(nul);
        Map<String, Object> badEmail = riderBody("Fine");
        badEmail.put("email", "a\u0000b@example.com");
        Map<String, Object> badItem = restaurantBody("Fine");
        badItem.put("menu_items", List.of(Map.of("name", nul, "price", 10)));

        record Attempt(String token, String path, Map<String, Object> body, String field) {}
        for (Attempt a : List.of(
                new Attempt(null, "/api/auth/register", customer, "name"),
                new Attempt(null, "/api/auth/register", badEmail, "email"),
                new Attempt(null, "/api/auth/register/restaurant", restaurant, "name"),
                new Attempt(null, "/api/auth/register/rider", rider, "name"),
                new Attempt(null, "/api/auth/register/rider", badEmail, "email"),
                new Attempt(admin, "/api/admin/restaurants", restaurant, "name"),
                new Attempt(admin, "/api/admin/restaurants", badItem, "menu_items[0].name"),
                new Attempt(admin, "/api/admin/riders", rider, "name"))) {
            call(Method.POST, a.token(), a.body(), a.path())
                    .statusCode(400)
                    .body("code", equalTo("validation-failed"))
                    .body("errors.field", hasItem(a.field()));
        }

        Account owner = apply("restaurant", restaurantBody("Menu Owner"));
        call(
                        Method.POST,
                        owner.token(),
                        Map.of("name", nul, "price", 10),
                        "/api/restaurants/{id}/menu/items",
                        owner.id())
                .statusCode(400)
                .body("errors.field", hasItem("name"));
        String itemId = call(
                        Method.POST,
                        owner.token(),
                        Map.of("name", "Soup", "price", 10),
                        "/api/restaurants/{id}/menu/items",
                        owner.id())
                .statusCode(201)
                .extract()
                .path("id");
        call(
                        Method.PATCH,
                        owner.token(),
                        Map.of("name", nul),
                        "/api/restaurants/{id}/menu/items/{item}",
                        owner.id(),
                        itemId)
                .statusCode(400)
                .body("errors.field", hasItem("name"));
        reject(owner.id(), Map.of("reason", nul)).statusCode(400).body("errors.field", hasItem("reason"));
    }

    // ---- restaurant gates

    @Test
    void pendingRestaurantIsHiddenAndCannotBeOrderedFromUntilApproved() {
        String name = tag() + " Diner";
        Account owner = apply("restaurant", restaurantBody(name));
        String customer = demo("customer1");
        String itemId = call(
                        Method.POST,
                        owner.token(),
                        Map.of("name", "Soup", "price", 90),
                        "/api/restaurants/{id}/menu/items",
                        owner.id())
                .statusCode(201)
                .extract()
                .path("id");
        call(Method.GET, owner.token(), null, "/api/restaurants/{id}/menu/items", owner.id())
                .statusCode(200)
                .body("items.name", contains("Soup"));

        for (String token : List.of(customer, demo("rider1"), demo("restaurant1"), owner.token())) {
            call(Method.GET, token, null, "/api/restaurants")
                    .statusCode(200)
                    .body("items.id", not(hasItem(owner.id().toString())))
                    .body("items[0]", not(hasKey("approval_status")));
        }
        call(Method.GET, admin(), null, "/api/restaurants")
                .statusCode(200)
                .body("items.find { it.id == '" + owner.id() + "' }.approval_status", equalTo("PENDING"));

        call(Method.GET, customer, null, "/api/restaurants/{id}/menu", owner.id())
                .statusCode(404)
                .body("code", equalTo("not-found"));
        for (String token : List.of(owner.token(), admin())) {
            call(Method.GET, token, null, "/api/restaurants/{id}/menu", owner.id())
                    .statusCode(200);
        }

        Map<String, Object> order = Map.of(
                "restaurant_id",
                owner.id().toString(),
                "items",
                List.of(Map.of("menu_item_id", itemId, "quantity", 1)));
        String key = UUID.randomUUID().toString();
        given().header("Authorization", "Bearer " + customer)
                .header("Idempotency-Key", key)
                .contentType(ContentType.JSON)
                .body(order)
                .post("/api/orders")
                .then()
                .statusCode(422)
                .contentType("application/problem+json")
                .body("code", equalTo("restaurant-not-approved"))
                .body("detail", equalTo("This restaurant is not accepting orders yet."));
        assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE restaurant_id = :id")
                        .param("id", owner.id())
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM idempotency_key WHERE idem_key = :k")
                        .param("k", key)
                        .query(Integer.class)
                        .single())
                .isZero();

        approve(owner.id()).statusCode(200);
        call(Method.GET, customer, null, "/api/restaurants")
                .body("items.id", hasItem(owner.id().toString()));
        call(Method.GET, customer, null, "/api/restaurants/{id}/menu", owner.id())
                .statusCode(200);
        given().header("Authorization", "Bearer " + customer)
                .header("Idempotency-Key", key)
                .contentType(ContentType.JSON)
                .body(order)
                .post("/api/orders")
                .then()
                .statusCode(201);
    }

    @Test
    void rejectingAnApprovedRestaurantSuspendsItButKeepsItsOrders() {
        Account owner = apply("restaurant", restaurantBody(tag() + " Suspended"));
        String itemId = call(
                        Method.POST,
                        owner.token(),
                        Map.of("name", "Soup", "price", 90),
                        "/api/restaurants/{id}/menu/items",
                        owner.id())
                .statusCode(201)
                .extract()
                .path("id");
        approve(owner.id()).statusCode(200);
        String customer = demo("customer1");
        Map<String, Object> order = Map.of(
                "restaurant_id",
                owner.id().toString(),
                "items",
                List.of(Map.of("menu_item_id", itemId, "quantity", 1)));
        String orderId = given().header("Authorization", "Bearer " + customer)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(ContentType.JSON)
                .body(order)
                .post("/api/orders")
                .then()
                .statusCode(201)
                .extract()
                .path("id");

        String replayKey = UUID.randomUUID().toString();
        String replayed = given().header("Authorization", "Bearer " + customer)
                .header("Idempotency-Key", replayKey)
                .contentType(ContentType.JSON)
                .body(order)
                .post("/api/orders")
                .then()
                .statusCode(201)
                .extract()
                .path("id");

        reject(owner.id(), Map.of("reason", "Licence expired"))
                .statusCode(200)
                .body("approval_status", equalTo("REJECTED"))
                .body("rejection_reason", equalTo("Licence expired"));

        call(Method.GET, customer, null, "/api/restaurants")
                .body("items.id", not(hasItem(owner.id().toString())));
        call(Method.GET, customer, null, "/api/restaurants/{id}/menu", owner.id())
                .statusCode(404);
        given().header("Authorization", "Bearer " + customer)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(ContentType.JSON)
                .body(order)
                .post("/api/orders")
                .then()
                .statusCode(422)
                .body("code", equalTo("restaurant-not-approved"));
        // a replay of a create that succeeded before the suspension still returns that order
        given().header("Authorization", "Bearer " + customer)
                .header("Idempotency-Key", replayKey)
                .contentType(ContentType.JSON)
                .body(order)
                .post("/api/orders")
                .then()
                .statusCode(201)
                .header("Idempotent-Replayed", "true")
                .body("id", equalTo(replayed));
        assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE restaurant_id = :id")
                        .param("id", owner.id())
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
        call(Method.GET, customer, null, "/api/orders/{id}", orderId)
                .statusCode(200)
                .body("status", equalTo("PLACED"));
    }

    // ---- approve / reject

    @Test
    void approveAndRejectFollowTheStateRules() {
        for (String kind : List.of("restaurant", "rider")) {
            Account a = apply(kind, restaurantBody("Flow " + kind));

            reject(a.id(), Map.of("reason", "  Blurry documents "))
                    .statusCode(200)
                    .body("id", equalTo(a.id().toString()))
                    .body("role", equalTo(kind.toUpperCase()))
                    .body("approval_status", equalTo("REJECTED"))
                    .body("rejection_reason", equalTo("Blurry documents"));
            me(a.token())
                    .body("approval_status", equalTo("REJECTED"))
                    .body("rejection_reason", equalTo("Blurry documents"));
            reject(a.id(), Map.of("reason", "x".repeat(200)))
                    .statusCode(200)
                    .body("rejection_reason", equalTo("x".repeat(200)));

            for (int i = 0; i < 2; i++) {
                approve(a.id())
                        .statusCode(200)
                        .body("approval_status", equalTo("APPROVED"))
                        .body("rejection_reason", nullValue());
            }
            me(a.token()).body("approval_status", equalTo("APPROVED")).body("rejection_reason", nullValue());
            assertThat(jdbc.sql("SELECT count(*) FROM " + kind + " WHERE id = :id AND reviewed_at IS NOT NULL")
                            .param("id", a.id())
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);

            for (Object body : List.of(Map.of(), Map.of("reason", "   "), Map.of("reason", "x".repeat(201)))) {
                reject(a.id(), body)
                        .statusCode(400)
                        .body("code", equalTo("validation-failed"))
                        .body("errors.field", hasItem("reason"));
            }
        }
        approve(UUID.randomUUID()).statusCode(404).body("code", equalTo("not-found"));
        reject(UUID.randomUUID(), Map.of("reason", "no")).statusCode(404);
        for (String who : List.of("customer1", "admin")) {
            UUID id = UUID.fromString(me(demo(who)).extract().path("id"));
            approve(id).statusCode(409).body("code", equalTo("not-approvable"));
            reject(id, Map.of("reason", "no")).statusCode(409).body("code", equalTo("not-approvable"));
        }
    }

    // ---- admin lists

    @Test
    void adminListsEachRoleWithFilterSearchPagingAndPendingCount() {
        String tag = tag();
        Account first = apply("rider", riderBody(tag + " One"));
        Account second = apply("rider", riderBody(tag + " Two"));
        Account third = apply("rider", riderBody(tag + " Three"));
        approve(third.id()).statusCode(200);
        int pendingRiders = jdbc.sql("SELECT count(*) FROM rider WHERE approval_status = 'PENDING'")
                .query(Integer.class)
                .single();

        users("role=RIDER&q=" + tag.toUpperCase())
                .body("total", equalTo(3))
                .body("page", equalTo(0))
                .body("size", equalTo(20))
                .body("pending", equalTo(pendingRiders))
                .body(
                        "items.id",
                        contains(
                                third.id().toString(),
                                second.id().toString(),
                                first.id().toString()))
                .body("items[0].approval_status", equalTo("APPROVED"))
                .body("items[0].capacity", equalTo(2))
                .body("items[0].active_load", equalTo(0))
                .body("items[0].online", equalTo(false))
                .body("items[0]", hasKey("phone"))
                .body("items[0]", hasKey("rejection_reason"))
                .body("items[0].created_at", notNullValue());
        users("role=RIDER&status=PENDING&size=1&page=1&q=" + tag)
                .body("total", equalTo(2))
                .body("items.id", contains(first.id().toString()));
        // q matches the email too, and LIKE wildcards are literal
        users("role=RIDER&q=" + first.email()).body("total", equalTo(1));
        users("role=RIDER&q=" + tag + "_").body("total", equalTo(0));

        call(Method.POST, first.token(), Map.of("lat", 12.97, "lng", 77.59), "/api/riders/{id}/location", first.id())
                .statusCode(202);
        users("role=RIDER&q=" + first.email()).body("items[0].online", equalTo(true));

        Account kitchen = apply("restaurant", restaurantBody(tag + " Kitchen"));
        call(
                        Method.POST,
                        kitchen.token(),
                        Map.of("name", "Soup", "price", 90),
                        "/api/restaurants/{id}/menu/items",
                        kitchen.id())
                .statusCode(201);
        users("role=RESTAURANT&status=PENDING&q=" + tag)
                .body("total", equalTo(1))
                .body("items[0].name", equalTo(tag + " Kitchen"))
                .body("items[0].menu_items", equalTo(1))
                .body("items[0].default_prep_minutes", equalTo(15))
                .body("items[0].lat", notNullValue())
                .body("items[0].lng", notNullValue());

        users("role=CUSTOMER&q=customer1@tomato.test")
                .body("total", equalTo(1))
                .body("pending", equalTo(0))
                .body("items[0].home_lat", notNullValue())
                .body("items[0].home_lng", notNullValue())
                .body("items[0]", not(hasKey("approval_status")));

        for (String bad : List.of(
                "x=1",
                "role=ADMIN",
                "role=NOBODY",
                "role=RIDER&status=MAYBE",
                "role=CUSTOMER&status=PENDING",
                "role=RIDER&size=101",
                "role=RIDER&size=0",
                "role=RIDER&page=-1")) {
            call(Method.GET, admin(), null, "/api/admin/users?" + bad).statusCode(400);
        }
        users("role=RIDER&size=100");
    }

    // ---- admin add rider and authorisation

    @Test
    void adminAddsAnApprovedRider() {
        Map<String, Object> body = riderBody("Hired Rider");
        body.put("phone", "9876543210");
        String id = call(Method.POST, admin(), body, "/api/admin/riders")
                .statusCode(201)
                .body("name", equalTo("Hired Rider"))
                .body("email", equalTo(body.get("email")))
                .extract()
                .path("id");
        me(login((String) body.get("email"), PASSWORD))
                .body("role", equalTo("RIDER"))
                .body("approval_status", equalTo("APPROVED"));
        assertThat(jdbc.sql("SELECT capacity FROM rider WHERE id = :id")
                        .param("id", UUID.fromString(id))
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
        call(Method.POST, admin(), body, "/api/admin/riders").statusCode(409).body("code", equalTo("conflict"));
        body.put("email", "bad");
        call(Method.POST, admin(), body, "/api/admin/riders").statusCode(400);
    }

    @Test
    void adminEndpointsAreAdminOnly() {
        Account pending = apply("rider", riderBody("Sneaky"));
        Map<String, Object> rider = riderBody("Nope");
        List<String> others = List.of(demo("customer1"), demo("restaurant1"), demo("rider1"), pending.token());
        String approve = "/api/admin/approvals/" + pending.id() + "/approve";
        String reject = "/api/admin/approvals/" + pending.id() + "/reject";
        record Endpoint(Method method, String path, Object body) {}
        for (Endpoint e : List.of(
                new Endpoint(Method.GET, "/api/admin/users?role=RIDER", null),
                new Endpoint(Method.POST, approve, null),
                new Endpoint(Method.POST, reject, Map.of("reason", "no")),
                new Endpoint(Method.POST, "/api/admin/riders", rider))) {
            call(e.method(), null, e.body(), e.path()).statusCode(401).body("code", equalTo("unauthorized"));
            for (String token : others) {
                call(e.method(), token, e.body(), e.path()).statusCode(403).body("code", equalTo("forbidden"));
            }
        }
        me(pending.token()).body("approval_status", equalTo("PENDING"));
        assertThat(countByEmail(rider.get("email"))).isZero();
    }

    @Test
    void seededAndAdminCreatedAccountsAreApproved() {
        assertThat(jdbc.sql("SELECT count(*) FROM rider r JOIN app_user u ON u.id = r.id"
                                + " WHERE u.email LIKE 'rider%@tomato.test' AND r.approval_status = 'APPROVED'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);
        assertThat(jdbc.sql("SELECT count(*) FROM restaurant r JOIN app_user u ON u.id = r.id"
                                + " WHERE u.email LIKE 'restaurant%@tomato.test' AND r.approval_status = 'APPROVED'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);
        Map<String, Object> body = restaurantBody("By Admin");
        String id = call(Method.POST, admin(), body, "/api/admin/restaurants")
                .statusCode(201)
                .extract()
                .path("id");
        me(login((String) body.get("email"), PASSWORD)).body("approval_status", equalTo("APPROVED"));
        call(Method.GET, demo("restaurant1"), null, "/api/restaurants").body("items.id", hasItem(id));
    }
}
