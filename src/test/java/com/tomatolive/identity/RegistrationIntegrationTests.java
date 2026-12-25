package com.tomatolive.identity;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;

import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

/** Customer sign-up and admin restaurant registration (T-029). Rate limiting has its own test class. */
@TestPropertySource(properties = {"app.demo-seed=true", "app.rate-limit.enabled=false"})
class RegistrationIntegrationTests extends IntegrationTest {

    private static final String DEMO_PASSWORD = "Demo@12345";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
    }

    private static String unique() {
        return "t029-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static Map<String, Object> signUp(String email) {
        return new HashMap<>(Map.of("email", email, "password", "Passw0rd!x", "name", "Ann Customer"));
    }

    private ValidatableResponse register(Map<String, Object> body) {
        return given().contentType(ContentType.JSON)
                .body(body)
                .post("/api/auth/register")
                .then();
    }

    private String login(String email, String password) {
        return given().contentType(ContentType.JSON)
                .body(Map.of("email", email, "password", password))
                .post("/api/auth/login")
                .then()
                .statusCode(200)
                .extract()
                .path("access_token");
    }

    private String adminToken() {
        return login("admin@tomato.test", DEMO_PASSWORD);
    }

    // ---- customer sign-up

    @Test
    void registerCreatesCustomerWhoseTokenWorksOnMeAndCanLogInAgain() {
        String email = unique() + "@example.com";
        var res = register(signUp(email))
                .statusCode(201)
                .body("token_type", equalTo("Bearer"))
                .body("role", equalTo("CUSTOMER"))
                .body("actor_id", notNullValue())
                .extract();
        String token = res.path("access_token");

        given().header("Authorization", "Bearer " + token)
                .get("/api/auth/me")
                .then()
                .statusCode(200)
                .body("id", equalTo(res.path("actor_id")))
                .body("role", equalTo("CUSTOMER"))
                .body("email", equalTo(email))
                .body("display_name", equalTo("Ann Customer"));

        login(email, "Passw0rd!x");
        String hash = jdbc.sql("SELECT password_hash FROM app_user WHERE email = :e")
                .param("e", email)
                .query(String.class)
                .single();
        assertThat(hash).startsWith("$2").isNotEqualTo("Passw0rd!x");
        assertThat(encoder.matches("Passw0rd!x", hash)).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM customer WHERE id = :id")
                        .param("id", UUID.fromString(res.path("actor_id")))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void registerNormalisesEmailAndDetectsDuplicatesCaseInsensitively() {
        String local = unique();
        register(signUp("  " + local.toUpperCase() + "@Example.COM ")).statusCode(201);
        assertThat(jdbc.sql("SELECT count(*) FROM app_user WHERE email = :e")
                        .param("e", local + "@example.com")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        register(signUp(local + "@example.com"))
                .statusCode(409)
                .contentType("application/problem+json")
                .body("code", equalTo("conflict"));
        // an existing seeded account of another role is a plain duplicate too, with no extra data
        var body =
                register(signUp("ADMIN@tomato.test")).statusCode(409).extract().asString();
        assertThat(body).doesNotContain("ADMIN", "admin@tomato.test");
        // the duplicate attempt must not have changed the existing account
        login("admin@tomato.test", DEMO_PASSWORD);
    }

    @Test
    void roleFieldIsIgnoredSoAnAdminCanNeverBeSelfRegistered() {
        for (String role : List.of("ADMIN", "RESTAURANT", "RIDER", "admin")) {
            Map<String, Object> body = signUp(unique() + "@example.com");
            body.put("role", role);
            body.put("roles", List.of(role));
            body.put("authorities", List.of("ROLE_ADMIN"));
            String token = register(body)
                    .statusCode(201)
                    .body("role", equalTo("CUSTOMER"))
                    .extract()
                    .path("access_token");
            given().header("Authorization", "Bearer " + token)
                    .get("/api/auth/me")
                    .then()
                    .body("role", equalTo("CUSTOMER"));
            given().header("Authorization", "Bearer " + token)
                    .post("/api/admin/restaurants")
                    .then()
                    .statusCode(403);
            assertThat(jdbc.sql("SELECT role FROM app_user WHERE email = :e")
                            .param("e", body.get("email"))
                            .query(String.class)
                            .single())
                    .isEqualTo("CUSTOMER");
        }
    }

    @Test
    void registerRejectsBadInputWith400() {
        String ok = unique() + "@example.com";
        for (String badEmail : List.of("", "   ", "not-an-email", "a@b", "@example.com", "a b@example.com")) {
            Map<String, Object> body = signUp(badEmail);
            register(body).statusCode(400).body("code", equalTo("validation-failed"));
        }
        for (String badPassword : List.of("short1", "alllettersnodigit", "12345678901", "", "a1".repeat(37))) {
            Map<String, Object> body = signUp(ok);
            body.put("password", badPassword);
            register(body)
                    .statusCode(400)
                    .body("code", equalTo("validation-failed"))
                    .body("errors.field", hasItem("password"));
        }
        // 72 characters but more than 72 bytes
        Map<String, Object> wide = signUp(ok);
        wide.put("password", "é1" + "é".repeat(35));
        register(wide).statusCode(400).body("errors.field", hasItem("password"));

        Map<String, Object> noName = signUp(ok);
        noName.put("name", " ");
        register(noName).statusCode(400).body("errors.field", hasItem("name"));
        Map<String, Object> missing = new HashMap<>();
        missing.put("email", ok);
        register(missing).statusCode(400);
        Map<String, Object> halfHome = signUp(ok);
        halfHome.put("home_lat", 12.9);
        register(halfHome).statusCode(400);
        Map<String, Object> badHome = signUp(ok);
        badHome.put("home_lat", 91);
        badHome.put("home_lng", 77.0);
        register(badHome).statusCode(400);

        assertThat(jdbc.sql("SELECT count(*) FROM app_user WHERE email = :e")
                        .param("e", ok)
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void registerStoresOptionalHomeLocation() {
        Map<String, Object> body = signUp(unique() + "@example.com");
        body.put("home_lat", 12.95);
        body.put("home_lng", 77.6);
        UUID id = UUID.fromString(register(body).statusCode(201).extract().path("actor_id"));
        var home = jdbc.sql("SELECT home_lat, home_lng FROM customer WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new double[] {rs.getDouble(1), rs.getDouble(2)})
                .single();
        assertThat(home).containsExactly(12.95, 77.6);
    }

    @Test
    void registerIsPublicAndMalformedBodyIsAProblem() {
        given().contentType(ContentType.JSON)
                .body("{not json")
                .post("/api/auth/register")
                .then()
                .statusCode(400)
                .contentType("application/problem+json");
    }

    // ---- admin restaurant registration

    private Map<String, Object> restaurantBody(String email) {
        Map<String, Object> body = new HashMap<>();
        body.put("email", email);
        body.put("password", "Resto-pass1");
        body.put("name", "Spice Route");
        body.put("lat", 12.9352);
        body.put("lng", 77.6245);
        return body;
    }

    private ValidatableResponse createRestaurant(String token, Object body) {
        var req = given().contentType(ContentType.JSON).body(body);
        if (token != null) {
            req = req.header("Authorization", "Bearer " + token);
        }
        return req.post("/api/admin/restaurants").then();
    }

    @Test
    void adminCreatesRestaurantWithMenuThatCanLogIn() {
        String email = unique() + "@resto.example.com";
        Map<String, Object> body = restaurantBody(email.toUpperCase());
        body.put("default_prep_minutes", 25);
        body.put("menu_items", List.of(Map.of("name", "Dosa", "price", 80.50), Map.of("name", "Idli", "price", "40")));

        var res = createRestaurant(adminToken(), body)
                .statusCode(201)
                .body("name", equalTo("Spice Route"))
                .body("email", equalTo(email))
                .body("id", notNullValue())
                .extract();
        UUID id = UUID.fromString(res.path("id"));

        var row = jdbc.sql("SELECT lat, lng, cell, default_prep_minutes, name FROM restaurant WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> Map.<String, Object>of(
                        "lat", rs.getDouble("lat"),
                        "cell", rs.getString("cell"),
                        "prep", rs.getInt("default_prep_minutes"),
                        "name", rs.getString("name")))
                .single();
        assertThat(row.get("cell")).isEqualTo(Geohash.cell(12.9352, 77.6245));
        assertThat(row.get("prep")).isEqualTo(25);
        assertThat(jdbc.sql("SELECT role FROM app_user WHERE id = :id")
                        .param("id", id)
                        .query(String.class)
                        .single())
                .isEqualTo("RESTAURANT");
        assertThat(jdbc.sql("SELECT price FROM menu_item WHERE restaurant_id = :id ORDER BY name")
                        .param("id", id)
                        .query(java.math.BigDecimal.class)
                        .list())
                .extracting(java.math.BigDecimal::doubleValue)
                .containsExactly(80.5, 40.0);

        String token = login(email, "Resto-pass1");
        given().header("Authorization", "Bearer " + token)
                .get("/api/auth/me")
                .then()
                .body("role", equalTo("RESTAURANT"));
        given().header("Authorization", "Bearer " + token)
                .get("/api/restaurants/{id}/menu", id)
                .then()
                .statusCode(200)
                .body("items.name", hasItem("Dosa"));
    }

    @Test
    void adminRestaurantWithoutMenuUsesDefaultPrepTime() {
        UUID id = UUID.fromString(createRestaurant(adminToken(), restaurantBody(unique() + "@resto.example.com"))
                .statusCode(201)
                .extract()
                .path("id"));
        assertThat(jdbc.sql("SELECT default_prep_minutes FROM restaurant WHERE id = :id")
                        .param("id", id)
                        .query(Integer.class)
                        .single())
                .isEqualTo(15);
        assertThat(jdbc.sql("SELECT count(*) FROM menu_item WHERE restaurant_id = :id")
                        .param("id", id)
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void adminRestaurantIsAdminOnly() {
        Map<String, Object> body = restaurantBody(unique() + "@resto.example.com");
        createRestaurant(null, body).statusCode(401).body("code", equalTo("unauthorized"));
        for (String who : List.of("customer1", "restaurant1", "rider1")) {
            createRestaurant(login(who + "@tomato.test", DEMO_PASSWORD), body)
                    .statusCode(403)
                    .body("code", equalTo("forbidden"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM app_user WHERE email = :e")
                        .param("e", body.get("email"))
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void adminRestaurantDuplicateEmailIs409AndInputIsValidated() {
        String token = adminToken();
        String email = unique() + "@resto.example.com";
        createRestaurant(token, restaurantBody(email)).statusCode(201);
        createRestaurant(token, restaurantBody(email)).statusCode(409).body("code", equalTo("conflict"));
        createRestaurant(token, restaurantBody("customer1@tomato.test")).statusCode(409);

        String fresh = unique() + "@resto.example.com";
        Object[][] bad = {
            {"lat", 85.06},
            {"lat", -85.06},
            {"lng", 180.5},
            {"lng", -181},
            {"default_prep_minutes", 0},
            {"default_prep_minutes", 121},
            {"password", "weakpass"},
            {"password", "Sh0rt"},
            {"name", ""},
            {"email", "nope"}
        };
        for (Object[] kv : bad) {
            Map<String, Object> body = restaurantBody(fresh);
            body.put((String) kv[0], kv[1]);
            createRestaurant(token, body)
                    .statusCode(400)
                    .body("code", equalTo("validation-failed"))
                    .body("errors.field", hasItem((String) kv[0]));
        }
        for (Object bm : List.of(
                List.of(Map.of("name", "", "price", 10)),
                List.of(Map.of("name", "Free", "price", 0)),
                List.of(Map.of("name", "Neg", "price", -1)),
                List.of(Map.of("name", "Frac", "price", 1.234)),
                List.of(Map.of("name", "Huge", "price", 200000)),
                List.of(Map.of("name", "Max+", "price", 100000.01)))) {
            Map<String, Object> body = restaurantBody(fresh);
            body.put("menu_items", bm);
            createRestaurant(token, body).statusCode(400);
        }
        Map<String, Object> noLat = restaurantBody(fresh);
        noLat.remove("lat");
        createRestaurant(token, noLat).statusCode(400).body("errors.field", hasItem("lat"));

        assertThat(jdbc.sql("SELECT count(*) FROM app_user WHERE email = :e")
                        .param("e", fresh)
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void latitudeBoundsAreInclusiveAndJustBeyondIsRejected() {
        String token = adminToken();
        for (double ok : new double[] {85.05, -85.05}) {
            Map<String, Object> body = restaurantBody(unique() + "@resto.example.com");
            body.put("lat", ok);
            createRestaurant(token, body).statusCode(201);
        }
        for (double bad : new double[] {85.0501, -85.0501}) {
            Map<String, Object> body = restaurantBody(unique() + "@resto.example.com");
            body.put("lat", bad);
            createRestaurant(token, body).statusCode(400).body("errors.field", hasItem("lat"));
        }
        Map<String, Object> max = restaurantBody(unique() + "@resto.example.com");
        max.put("menu_items", List.of(Map.of("name", "Top", "price", 100000)));
        createRestaurant(token, max).statusCode(201);
    }

    @Test
    void invalidMenuItemLeavesNoRestaurantBehind() {
        String email = unique() + "@resto.example.com";
        Map<String, Object> body = restaurantBody(email);
        body.put("menu_items", List.of(Map.of("name", "x".repeat(101), "price", 5)));
        createRestaurant(adminToken(), body).statusCode(400);
        assertThat(jdbc.sql("SELECT count(*) FROM app_user WHERE email = :e")
                        .param("e", email)
                        .query(Integer.class)
                        .single())
                .isZero();
    }
}
