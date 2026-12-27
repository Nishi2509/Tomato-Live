package com.tomatolive.identity;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;

import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.http.Method;
import io.restassured.response.ValidatableResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** Self-service profile, password change and the admin editing accounts (T-039). */
@TestPropertySource(properties = {"app.demo-seed=true", "app.rate-limit.enabled=false"})
class ProfileIntegrationTests extends IntegrationTest {

    private static final String DEMO_PASSWORD = "Demo@12345";
    private static final String PASSWORD = "Passw0rd!x";
    private static final String PROFILE = "/api/me/profile";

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

    private static String unique() {
        return "t039" + UUID.randomUUID().toString().substring(0, 8);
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

    private static Account register(String path, Map<String, Object> extra) {
        String email = unique() + "@example.com";
        var body = new java.util.HashMap<String, Object>(extra);
        body.put("email", email);
        body.put("password", PASSWORD);
        body.putIfAbsent("name", "Before " + unique());
        var res = call(Method.POST, null, body, path).statusCode(201).extract();
        return new Account(UUID.fromString(res.path("actor_id")), email, res.path("access_token"));
    }

    private static Account customer() {
        return register("/api/auth/register", Map.of("home_lat", 12.9352, "home_lng", 77.6245));
    }

    private static Account restaurant() {
        return register("/api/auth/register/restaurant", Map.of("lat", 12.9352, "lng", 77.6245));
    }

    private static Account rider() {
        return register("/api/auth/register/rider", Map.of("phone", "+919876543210"));
    }

    private static ValidatableResponse login(String email, String password) {
        return call(Method.POST, null, Map.of("email", email, "password", password), "/api/auth/login");
    }

    private static String demo(String who) {
        return login(who + "@tomato.test", DEMO_PASSWORD)
                .statusCode(200)
                .extract()
                .path("access_token");
    }

    private static ValidatableResponse patch(String token, Object body) {
        return call(Method.PATCH, token, body, PROFILE);
    }

    private static ValidatableResponse adminPatch(Object id, Object body) {
        return call(Method.PATCH, demo("admin"), body, "/api/admin/users/{id}", id);
    }

    private static ValidatableResponse profile(String token) {
        return call(Method.GET, token, null, PROFILE).statusCode(200);
    }

    private String column(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(String.class).single();
    }

    // ---- own profile

    @Test
    void customerEditsNameAndHomeAndTheNextOrderUsesTheNewHome() {
        Account c = customer();
        profile(c.token())
                .body("role", equalTo("CUSTOMER"))
                .body("email", equalTo(c.email()))
                .body("home_lat", equalTo(12.9352f))
                .body("phone", nullValue())
                .body("lat", nullValue());

        patch(c.token(), Map.of("name", "  New Name  ", "home_lat", 12.9716, "home_lng", 77.5946))
                .statusCode(200)
                .body("name", equalTo("New Name"))
                .body("home_lat", equalTo(12.9716f))
                .body("home_lng", equalTo(77.5946f));
        call(Method.GET, c.token(), null, "/api/auth/me").body("display_name", equalTo("New Name"));

        String restaurantId =
                column("SELECT id::text FROM app_user WHERE email = 'restaurant1@tomato.test' AND id <> :id", c.id());
        String itemId = call(Method.GET, c.token(), null, "/api/restaurants/{id}/menu", restaurantId)
                .extract()
                .path("items[0].id");
        given().contentType(ContentType.JSON)
                .header("Authorization", "Bearer " + c.token())
                .header("Idempotency-Key", unique())
                .body(Map.of("restaurant_id", restaurantId, "items", List.of(Map.of("item_id", itemId))))
                .post("/api/orders")
                .then()
                .statusCode(201)
                .body("delivery.lat", equalTo(12.9716f))
                .body("delivery.lng", equalTo(77.5946f));

        // an existing order keeps its drop-off
        patch(c.token(), Map.of("home_lat", 12.95, "home_lng", 77.61)).statusCode(200);
        assertThat(jdbc.sql("SELECT drop_lat FROM orders WHERE customer_id = :id")
                        .param("id", c.id())
                        .query(Double.class)
                        .single())
                .isEqualTo(12.9716);
    }

    @Test
    void emailAndRoleAreIgnoredAndAnEmptyPatchChangesNothing() {
        Account c = customer();
        patch(c.token(), Map.of("email", "other@example.com", "role", "ADMIN"))
                .statusCode(200)
                .body("email", equalTo(c.email()))
                .body("role", equalTo("CUSTOMER"));
        patch(c.token(), Map.of()).statusCode(200).body("home_lat", equalTo(12.9352f));
    }

    @Test
    void riderEditsAndRemovesPhone() {
        Account r = rider();
        profile(r.token()).body("role", equalTo("RIDER")).body("phone", equalTo("+919876543210"));
        patch(r.token(), Map.of("name", "Fast Rider", "phone", "+441234567890"))
                .statusCode(200)
                .body("name", equalTo("Fast Rider"))
                .body("phone", equalTo("+441234567890"));
        patch(r.token(), Map.of("name", "Faster")).body("phone", equalTo("+441234567890"));
        patch(r.token(), Map.of("phone", "")).statusCode(200).body("phone", nullValue());
    }

    @Test
    void restaurantEditsNameAndLocation() {
        Account r = restaurant();
        String name = "Spice " + unique();
        patch(r.token(), Map.of("name", name, "lat", 13.0827, "lng", 80.2707))
                .statusCode(200)
                .body("name", equalTo(name))
                .body("lat", equalTo(13.0827f))
                .body("lng", equalTo(80.2707f));
        assertThat(column("SELECT name FROM restaurant WHERE id = :id", r.id())).isEqualTo(name);
        assertThat(column("SELECT cell FROM restaurant WHERE id = :id", r.id()))
                .isEqualTo(Geohash.cell(13.0827, 80.2707));
        call(Method.GET, demo("admin"), null, "/api/restaurants")
                .body("items.find { it.id == '%s' }.lat".formatted(r.id()), equalTo(13.0827f));
    }

    @Test
    void restaurantRenameToATakenNameIsAConflict() {
        Account r = restaurant();
        String before = column("SELECT name FROM restaurant WHERE id = :id", r.id());
        patch(r.token(), Map.of("name", "demo biryani house", "lat", 13.0, "lng", 80.0))
                .statusCode(409)
                .body("code", equalTo("conflict"));
        adminPatch(r.id(), Map.of("name", "Demo Biryani House")).statusCode(409);
        profile(r.token()).body("name", equalTo(before)).body("lat", equalTo(12.9352f));
        // keeping or re-casing your own name is not a conflict
        patch(r.token(), Map.of("name", before)).statusCode(200);
        patch(r.token(), Map.of("name", before.toUpperCase())).statusCode(200);
    }

    @Test
    void adminEditsOwnName() {
        String admin = demo("admin");
        profile(admin).body("role", equalTo("ADMIN")).body("name", equalTo("Demo Admin"));
        patch(admin, Map.of("name", "Boss")).statusCode(200).body("name", equalTo("Boss"));
        patch(admin, Map.of("name", "Demo Admin")).statusCode(200);
        patch(admin, Map.of("phone", "+919876543210")).statusCode(400);
    }

    @Test
    void invalidAndWrongRoleFieldsAre400() {
        Account c = customer();
        Account r = restaurant();
        Account d = rider();
        record Bad(Account who, Map<String, Object> body, String field) {}
        List<Bad> cases = List.of(
                new Bad(c, Map.of("phone", "+919876543210"), "phone"),
                new Bad(c, Map.of("lat", 1.0, "lng", 1.0), "lat"),
                new Bad(c, Map.of("home_lat", 12.0), "home_complete"),
                new Bad(c, Map.of("home_lat", 90.5, "home_lng", 1.0), "home_lat"),
                new Bad(c, Map.of("home_lat", 1.0, "home_lng", 181.0), "home_lng"),
                new Bad(c, Map.of("name", "   "), "name"),
                new Bad(c, Map.of("name", "x".repeat(101)), "name"),
                new Bad(c, Map.of("name", "a\u0000b"), "name"),
                new Bad(r, Map.of("home_lat", 1.0, "home_lng", 1.0), "home_lat"),
                new Bad(r, Map.of("phone", "+919876543210"), "phone"),
                new Bad(r, Map.of("lng", 77.0), "location_complete"),
                new Bad(r, Map.of("lat", 85.06, "lng", 1.0), "lat"),
                new Bad(d, Map.of("phone", "12ab"), "phone"),
                new Bad(d, Map.of("lat", 1.0, "lng", 1.0), "lat"),
                new Bad(d, Map.of("home_lat", 1.0, "home_lng", 1.0), "home_lat"));
        for (Bad bad : cases) {
            patch(bad.who().token(), bad.body())
                    .statusCode(400)
                    .body("code", equalTo("validation-failed"))
                    .body("errors.field", hasItem(bad.field()));
        }
        // a rejected request changes nothing
        patch(c.token(), Map.of("name", "Half", "phone", "+919876543210")).statusCode(400);
        assertThat(column("SELECT display_name FROM app_user WHERE id = :id", c.id()))
                .startsWith("Before");
    }

    @Test
    void profileNeedsAuthentication() {
        call(Method.GET, null, null, PROFILE).statusCode(401);
        patch(null, Map.of("name", "x")).statusCode(401);
        call(Method.POST, null, Map.of(), "/api/me/password").statusCode(401);
    }

    // ---- password

    @Test
    void passwordChangeReplacesTheOldPassword() {
        Account c = customer();
        call(Method.POST, c.token(), passwords(PASSWORD, "Brand-new-1"), "/api/me/password")
                .statusCode(204);
        login(c.email(), PASSWORD).statusCode(401);
        login(c.email(), "Brand-new-1").statusCode(200);
        profile(c.token()); // the token issued before the change keeps working
    }

    @Test
    void sharedDemoAccountPasswordCannotBeChanged() {
        String token = login("rider1@tomato.test", "Demo@12345")
                .statusCode(200)
                .extract()
                .path("access_token");
        call(Method.POST, token, passwords("Demo@12345", "Brand-new-1"), "/api/me/password")
                .statusCode(403)
                .body("code", equalTo("forbidden"));
        login("rider1@tomato.test", "Demo@12345").statusCode(200);
    }

    @Test
    void wrongCurrentOrWeakNewPasswordIsRejected() {
        Account c = customer();
        call(Method.POST, c.token(), passwords("Wrong-pass-1", "Brand-new-1"), "/api/me/password")
                .statusCode(400)
                .body("code", equalTo("wrong-current-password"));
        for (String weak : List.of("short1", "onlyletters", "1234567890", "a1" + "é".repeat(40))) {
            call(Method.POST, c.token(), passwords(PASSWORD, weak), "/api/me/password")
                    .statusCode(400)
                    .body("code", equalTo("validation-failed"))
                    .body("errors.field", hasItem("new_password"));
        }
        call(Method.POST, c.token(), Map.of("new_password", "Brand-new-1"), "/api/me/password")
                .statusCode(400)
                .body("errors.field", hasItem("current_password"));
        login(c.email(), PASSWORD).statusCode(200);
    }

    private static Map<String, String> passwords(String current, String next) {
        return Map.of("current_password", current, "new_password", next);
    }

    // ---- admin

    @Test
    void adminEditsCustomerRiderAndRestaurant() {
        Account c = customer();
        adminPatch(c.id(), Map.of("name", "Edited C", "home_lat", 12.9, "home_lng", 77.6))
                .statusCode(200)
                .body("name", equalTo("Edited C"))
                .body("home_lat", equalTo(12.9f))
                .body("role", equalTo("CUSTOMER"));
        profile(c.token()).body("name", equalTo("Edited C"));

        Account d = rider();
        adminPatch(d.id(), Map.of("name", "Edited D", "phone", "+15551234567", "approval_status", "APPROVED"))
                .statusCode(200)
                .body("name", equalTo("Edited D"))
                .body("phone", equalTo("+15551234567"))
                .body("approval_status", equalTo("PENDING"));

        Account r = restaurant();
        String name = "Edited R " + unique();
        adminPatch(r.id(), Map.of("name", name, "lat", 12.97, "lng", 77.59))
                .statusCode(200)
                .body("name", equalTo(name))
                .body("lat", equalTo(12.97f));
        adminPatch(r.id(), Map.of("phone", "+15551234567")).statusCode(400).body("errors.field", hasItem("phone"));
    }

    @Test
    void adminEditIsAdminOnlyAndUnknownIdsAre404() {
        Account c = customer();
        for (String who : List.of("customer1", "restaurant1", "rider1")) {
            call(Method.PATCH, demo(who), Map.of("name", "Nope"), "/api/admin/users/{id}", c.id())
                    .statusCode(403)
                    .body("code", equalTo("forbidden"));
        }
        call(Method.PATCH, null, Map.of("name", "Nope"), "/api/admin/users/{id}", c.id())
                .statusCode(401);
        adminPatch(UUID.randomUUID(), Map.of("name", "x")).statusCode(404).body("code", equalTo("not-found"));
        UUID adminId = jdbc.sql("SELECT id FROM app_user WHERE email = 'admin@tomato.test'")
                .query(UUID.class)
                .single();
        adminPatch(adminId, Map.of("name", "x")).statusCode(404);
        assertThat(column("SELECT display_name FROM app_user WHERE id = :id", c.id()))
                .startsWith("Before");
    }
}
