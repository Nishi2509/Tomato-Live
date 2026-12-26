package com.tomatolive.settings.internal;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** REQ-021: the admin-set delivery radius, the restaurant list and the order refusal. */
class DeliveryRadiusIntegrationTests extends IntegrationTest {

    private static final String SETTINGS = "/api/admin/settings/delivery";
    private static final double METERS_PER_DEGREE = 111_195.0;

    /** Far from every other test's restaurants, so the filtered list holds only this class's rows. */
    private static final GeoPoint HOME = new GeoPoint(-33.0, 20.0);

    @LocalServerPort
    int port;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ActorProvisioning provisioning;

    @Autowired
    ApplicationContext ctx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DeliverySettingsService service;

    @Autowired
    AppSettingRepository repository;

    private final List<UUID> created = new ArrayList<>();
    private String admin;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        admin = token(UUID.randomUUID(), Role.ADMIN);
    }

    /** The context and its database are shared with other classes: leave the default radius and no rows behind. */
    @AfterEach
    void restore() {
        service.update(10);
        jdbc.sql("DELETE FROM app_setting").update();
        // Moved out of the way (orders still reference them), so a later test does not list them.
        for (UUID id : created) {
            jdbc.sql("UPDATE restaurant SET lat = 0, lng = 0 WHERE id = :id")
                    .param("id", id)
                    .update();
        }
    }

    // ---------- admin API (AC-021.1) ----------

    @Test
    void adminReadsTheDefaultAndChangesItWithDecimals() {
        as(admin).get(SETTINGS).then().statusCode(200).body("max_delivery_km", equalTo(10.0f));

        put(admin, Map.of("max_delivery_km", 2.5)).then().statusCode(200).body("max_delivery_km", equalTo(2.5f));
        as(admin).get(SETTINGS).then().body("max_delivery_km", equalTo(2.5f));

        put(admin, Map.of("max_delivery_km", 1)).then().statusCode(200);
        put(admin, Map.of("max_delivery_km", 100)).then().statusCode(200);
    }

    @Test
    void theStoredValueSurvivesAFreshReadAndWinsOverConfig() {
        assertThat(new DeliverySettingsService(repository, 7).maxDeliveryKm()).isEqualTo(7);

        put(admin, Map.of("max_delivery_km", 42.5)).then().statusCode(200);

        assertThat(new DeliverySettingsService(repository, 7).maxDeliveryKm()).isEqualTo(42.5);
    }

    @Test
    void outOfRangeOrMissingValuesAreRefusedWithFieldErrors() {
        for (Object body : List.of(
                Map.of("max_delivery_km", 0.9),
                Map.of("max_delivery_km", 100.1),
                Map.of("max_delivery_km", -5),
                Map.of("max_delivery_km", "NaN"),
                Map.of())) {
            put(admin, body)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errors.field", hasItem("max_delivery_km"));
        }
        put(admin, Map.of("max_delivery_km", "far")).then().statusCode(400);
        as(admin).get(SETTINGS).then().body("max_delivery_km", equalTo(10.0f));
    }

    @Test
    void onlyAnAdminMayReadOrChangeIt() {
        for (Role role : List.of(Role.CUSTOMER, Role.RESTAURANT, Role.RIDER)) {
            String other = token(UUID.randomUUID(), role);
            as(other).get(SETTINGS).then().statusCode(403);
            put(other, Map.of("max_delivery_km", 50)).then().statusCode(403);
        }
        given().get(SETTINGS).then().statusCode(401);
        given().contentType(ContentType.JSON)
                .body(Map.of("max_delivery_km", 50))
                .put(SETTINGS)
                .then()
                .statusCode(401);
        as(admin).get(SETTINGS).then().body("max_delivery_km", equalTo(10.0f));
    }

    @Test
    void theApiIsDocumented() {
        given().get("/v3/api-docs")
                .then()
                .statusCode(200)
                .body("paths.'" + SETTINGS + "'", hasKey("get"))
                .body("paths.'" + SETTINGS + "'", hasKey("put"));
    }

    // ---------- orders (AC-021.2) ----------

    @Test
    void anOrderBeyondTheRadiusIsRefusedWithoutARowOrAStoredKey() {
        UUID restaurant = restaurant("Far kitchen", 12_400);
        UUID customer = customer(HOME);
        String key = "radius-" + UUID.randomUUID();

        order(customer, restaurant, key, null)
                .then()
                .statusCode(422)
                .contentType("application/problem+json")
                .body("code", equalTo("out-of-delivery-range"))
                .body(
                        "detail",
                        equalTo("This restaurant does not deliver to your location (12.4 km away;"
                                + " the limit is 10 km)."));
        assertThat(rows("orders", customer)).isZero();
        assertThat(rows("idempotency_key", customer)).isZero();

        // The same key and body is evaluated again, not replayed, once the radius allows it.
        put(admin, Map.of("max_delivery_km", 15)).then().statusCode(200);
        Response accepted = order(customer, restaurant, key, null);
        accepted.then().statusCode(201).header("Idempotent-Replayed", nullValue());
        assertThat(rows("orders", customer)).isEqualTo(1);

        // A stored success is still replayed after the radius shrinks again.
        put(admin, Map.of("max_delivery_km", 1)).then().statusCode(200);
        order(customer, restaurant, key, null)
                .then()
                .statusCode(201)
                .header("Idempotent-Replayed", "true")
                .body("id", equalTo(accepted.<String>path("id")));
    }

    @Test
    void theGivenDropOffIsWhatCounts() {
        UUID restaurant = restaurant("Near kitchen", 1_000);
        UUID customer = customer(HOME);

        order(customer, restaurant, "drop-far-" + UUID.randomUUID(), north(21_000))
                .then()
                .statusCode(422)
                .body("code", equalTo("out-of-delivery-range"));
        order(customer, restaurant, "drop-near-" + UUID.randomUUID(), north(10_900))
                .then()
                .statusCode(201);
    }

    @Test
    void changingTheRadiusChangesTheOutcomeAtOnce() {
        UUID restaurant = restaurant("Middle kitchen", 4_000);
        UUID customer = customer(HOME);

        order(customer, restaurant, "a-" + UUID.randomUUID(), null).then().statusCode(201);
        put(admin, Map.of("max_delivery_km", 3)).then().statusCode(200);
        order(customer, restaurant, "b-" + UUID.randomUUID(), null)
                .then()
                .statusCode(422)
                .body(
                        "detail",
                        equalTo("This restaurant does not deliver to your location (4 km away; the limit is 3 km)."));
    }

    // ---------- restaurant list (AC-021.3) ----------

    @Test
    void aCustomerWithAHomeGetsRestaurantsInRangeClosestFirst() {
        UUID five = restaurant("Radius A five", 5_000);
        UUID tieB = restaurant("Radius C tie", 2_000);
        UUID tieA = restaurant("Radius B tie", 2_000);
        UUID fifteen = restaurant("Radius D fifteen", 15_000);
        String customer = token(customer(HOME), Role.CUSTOMER);

        Response res = as(customer).get("/api/restaurants");
        res.then().statusCode(200);
        assertThat(res.<List<String>>path("items.id"))
                .containsExactly(tieA.toString(), tieB.toString(), five.toString());
        assertThat(res.<List<Float>>path("items.distance_km")).containsExactly(2.0f, 2.0f, 5.0f);
        res.then()
                .body("items[0].name", equalTo("Radius B tie"))
                .body("items[0].default_prep_minutes", equalTo(15))
                .body("items[0]", hasKey("lat"));

        put(admin, Map.of("max_delivery_km", 20)).then().statusCode(200);
        assertThat(as(customer).get("/api/restaurants").<List<String>>path("items.id"))
                .containsExactly(tieA.toString(), tieB.toString(), five.toString(), fifteen.toString());

        put(admin, Map.of("max_delivery_km", 1)).then().statusCode(200);
        as(customer)
                .get("/api/restaurants")
                .then()
                .body("items.size()", equalTo(0))
                .body("filtered_by_distance", equalTo(true));
    }

    @Test
    void othersGetEveryRestaurantByNameWithoutADistance() {
        UUID far = restaurant("Radius Z far", 500_000);
        UUID near = restaurant("Radius Y near", 1_000);
        UUID homeless = customer(HOME);
        jdbc.sql("UPDATE customer SET home_lat = NULL, home_lng = NULL WHERE id = :id")
                .param("id", homeless)
                .update();

        for (String viewer : List.of(admin, token(homeless, Role.CUSTOMER))) {
            Response res = as(viewer).get("/api/restaurants");
            res.then()
                    .statusCode(200)
                    .body("filtered_by_distance", equalTo(false))
                    .body("items[0]", not(hasKey("distance_km")));
            List<String> ids = res.path("items.id");
            assertThat(ids).containsSubsequence(near.toString(), far.toString());
            assertThat(res.<List<Object>>path("items.distance_km")).containsOnlyNulls();
        }
    }

    // ---------- helpers ----------

    private static GeoPoint north(double meters) {
        return new GeoPoint(HOME.lat() + meters / METERS_PER_DEGREE, HOME.lng());
    }

    private UUID restaurant(String name, double metersFromHome) {
        UUID id = tx.execute(s -> provisioning.createRestaurants(List.of(north(metersFromHome))))
                .get(0);
        jdbc.sql("UPDATE restaurant SET name = :name WHERE id = :id")
                .param("name", name)
                .param("id", id)
                .update();
        created.add(id);
        return id;
    }

    private UUID customer(GeoPoint home) {
        return tx.execute(s -> provisioning.createCustomers(List.of(home))).get(0);
    }

    private long rows(String table, UUID customer) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE customer_id = :id")
                .param("id", customer)
                .query(Long.class)
                .single();
    }

    private Response order(UUID customer, UUID restaurant, String key, GeoPoint drop) {
        Map<String, Object> items = Map.of("item_id", "thali", "quantity", 1, "price", 100);
        Map<String, Object> body = drop == null
                ? Map.of("restaurant_id", restaurant, "items", List.of(items))
                : Map.of(
                        "restaurant_id",
                        restaurant,
                        "items",
                        List.of(items),
                        "delivery",
                        Map.of("lat", drop.lat(), "lng", drop.lng()));
        return as(token(customer, Role.CUSTOMER))
                .header("Idempotency-Key", key)
                .body(body)
                .post("/api/orders");
    }

    private Response put(String token, Object body) {
        return as(token).body(body).put(SETTINGS);
    }

    private static RequestSpecification as(String token) {
        return given().header("Authorization", "Bearer " + token).contentType(ContentType.JSON);
    }

    private String token(UUID id, Role role) {
        return ctx.getBean(TokenIssuer.class).issue(id, role);
    }
}
