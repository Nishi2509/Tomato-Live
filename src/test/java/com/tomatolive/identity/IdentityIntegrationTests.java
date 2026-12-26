package com.tomatolive.identity;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = "app.demo-seed=true")
class IdentityIntegrationTests extends IntegrationTest {

    private static final String PASSWORD = "Demo@12345";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ActorDirectory directory;

    @Autowired
    ActorProvisioning provisioning;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    List<ApplicationRunner> runners;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
    }

    private String login(String email) {
        return given().contentType(ContentType.JSON)
                .body(Map.of("email", email, "password", PASSWORD))
                .post("/api/auth/login")
                .then()
                .statusCode(200)
                .extract()
                .path("access_token");
    }

    @Test
    void loginIssuesTokenThatWorksOnMe() {
        var res = given().contentType(ContentType.JSON)
                .body(Map.of("email", "customer1@tomato.test", "password", PASSWORD))
                .post("/api/auth/login")
                .then()
                .statusCode(200)
                .body("token_type", equalTo("Bearer"))
                .body("role", equalTo("CUSTOMER"))
                .body("expires_in", equalTo(86400))
                .body("actor_id", notNullValue())
                .extract();
        String token = res.path("access_token");

        given().header("Authorization", "Bearer " + token)
                .get("/api/auth/me")
                .then()
                .statusCode(200)
                .body("id", equalTo(res.path("actor_id")))
                .body("role", equalTo("CUSTOMER"))
                .body("email", equalTo("customer1@tomato.test"));
    }

    @Test
    void emailIsCaseInsensitive() {
        login("ADMIN@Tomato.Test");
    }

    @Test
    void wrongPasswordAndUnknownEmailGive401Problem() {
        for (var body : List.of(
                Map.of("email", "customer1@tomato.test", "password", "nope"),
                Map.of("email", "ghost@tomato.test", "password", PASSWORD))) {
            given().contentType(ContentType.JSON)
                    .body(body)
                    .post("/api/auth/login")
                    .then()
                    .statusCode(401)
                    .contentType("application/problem+json")
                    .body("code", equalTo("unauthorized"));
        }
    }

    @Test
    void missingFieldGives400() {
        given().contentType(ContentType.JSON)
                .body(Map.of("email", "customer1@tomato.test"))
                .post("/api/auth/login")
                .then()
                .statusCode(400)
                .body("code", equalTo("validation-failed"))
                .body("errors[0].field", equalTo("password"));
    }

    @Test
    void meWithoutTokenIs401() {
        given().get("/api/auth/me").then().statusCode(401).body("code", equalTo("unauthorized"));
    }

    @Test
    void menuReturnsItemsWithPrices() {
        UUID restaurant = jdbc.sql("SELECT id FROM restaurant WHERE name = 'Demo Biryani House'")
                .query(UUID.class)
                .single();
        given().header("Authorization", "Bearer " + login("customer1@tomato.test"))
                .get("/api/restaurants/{id}/menu", restaurant)
                .then()
                .statusCode(200)
                .body("items", hasSize(3))
                .body("items[0].id", notNullValue())
                .body("items.name", org.hamcrest.Matchers.hasItem("Chicken Biryani"))
                .body("items.find { it.name == 'Chicken Biryani' }.price", equalTo(249.00f));
    }

    @Test
    void unknownRestaurantMenuIs404() {
        given().header("Authorization", "Bearer " + login("customer1@tomato.test"))
                .get("/api/restaurants/{id}/menu", UUID.randomUUID())
                .then()
                .statusCode(404)
                .contentType("application/problem+json")
                .body("code", equalTo("not-found"));
    }

    @Test
    void menuRequiresAuthentication() {
        given().get("/api/restaurants/{id}/menu", UUID.randomUUID()).then().statusCode(401);
    }

    @Test
    void seedHasExpectedShapeAndIsIdempotent() {
        int users = jdbc.sql("SELECT count(*) FROM app_user WHERE email LIKE '%@tomato.test'")
                .query(Integer.class)
                .single();
        assertThat(users).isEqualTo(1 + 3 + 3 + 3); // admin, customers, restaurants, riders
        assertThat(jdbc.sql("SELECT count(*) FROM rider WHERE capacity = 2 AND active_load = 0 AND pending_offers = 0")
                        .query(Integer.class)
                        .single())
                .isGreaterThanOrEqualTo(3);

        runners.forEach(r -> {
            try {
                r.run(org.mockito.Mockito.mock(ApplicationArguments.class));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        int again = jdbc.sql("SELECT count(*) FROM app_user WHERE email LIKE '%@tomato.test'")
                .query(Integer.class)
                .single();
        assertThat(again).isEqualTo(users);
        assertThat(jdbc.sql("SELECT count(*) FROM menu_item m JOIN restaurant r ON r.id = m.restaurant_id"
                                + " WHERE r.name LIKE 'Demo %'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(9);
    }

    @Test
    void directoryExposesLocationsCellAndMenu() {
        UUID id = jdbc.sql("SELECT id FROM restaurant WHERE name = 'Demo Pizza Corner'")
                .query(UUID.class)
                .single();
        var info = directory.restaurant(id).orElseThrow();
        assertThat(info.cell()).isEqualTo(Geohash.cell(info.location()));
        assertThat(info.defaultPrepMinutes()).isEqualTo(15);
        assertThat(directory.menu(id)).hasSize(3);
        assertThat(directory.restaurant(UUID.randomUUID())).isEmpty();

        UUID customer = jdbc.sql("SELECT id FROM app_user WHERE email = 'customer1@tomato.test'")
                .query(UUID.class)
                .single();
        assertThat(directory.customerHome(customer)).contains(new GeoPoint(12.9352, 77.6245));
        assertThat(directory.customerExists(customer)).isTrue();
        assertThat(directory.customerHome(UUID.randomUUID())).isEmpty();
    }

    @Test
    void bulkProvisioning500CustomersAndRestaurantsIsFast() {
        List<GeoPoint> points = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            points.add(new GeoPoint(12.9 + i * 0.0001, 77.6 + i * 0.0001));
        }
        long start = System.nanoTime();
        List<UUID>[] created = new List[2];
        tx.executeWithoutResult(s -> {
            created[0] = provisioning.createCustomers(points);
            created[1] = provisioning.createRestaurants(points);
        });
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(took).isLessThan(Duration.ofSeconds(2));
        assertThat(created[0]).hasSize(500).doesNotHaveDuplicates();
        assertThat(created[1]).hasSize(500);
        assertThat(directory.menu(created[1].get(7))).hasSize(3);
        assertThat(directory.restaurant(created[1].get(7)).orElseThrow().cell()).isEqualTo(Geohash.cell(points.get(7)));
        assertThat(directory.customerHome(created[0].get(3))).contains(points.get(3));
    }

    @Test
    void riderUsersAreCreatedWithoutCredentials() {
        List<UUID> ids = provisioning.createRiderUsers(3);
        assertThat(ids).hasSize(3);
        assertThat(jdbc.sql("SELECT count(*) FROM app_user WHERE role = 'RIDER' AND email IS NULL AND id IN (:ids)")
                        .param("ids", ids)
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);
    }
}
