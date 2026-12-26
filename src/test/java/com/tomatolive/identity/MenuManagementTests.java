package com.tomatolive.identity;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** REQ-015 and REQ-016: restaurant list and owner-managed menus. */
@TestPropertySource(properties = "app.demo-seed=true")
class MenuManagementTests extends IntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ActorProvisioning provisioning;

    @Autowired
    org.springframework.context.ApplicationContext ctx;

    UUID restaurant;
    UUID other;
    String restaurantToken;
    String otherToken;
    String customerToken;
    UUID customer;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        List<UUID> rs = tx.execute(
                s -> provisioning.createRestaurants(List.of(new GeoPoint(12.90, 77.60), new GeoPoint(12.91, 77.61))));
        restaurant = rs.get(0);
        other = rs.get(1);
        customer = tx.execute(s -> provisioning.createCustomers(List.of(new GeoPoint(12.93, 77.62))))
                .get(0);
        restaurantToken = token(restaurant, Role.RESTAURANT);
        otherToken = token(other, Role.RESTAURANT);
        customerToken = token(customer, Role.CUSTOMER);
    }

    private String token(UUID id, Role role) {
        return ctx.getBean(TokenIssuer.class).issue(id, role);
    }

    private static RequestSpecification as(String token) {
        return given().header("Authorization", "Bearer " + token).contentType(ContentType.JSON);
    }

    private Response addItem(String token, UUID restaurantId, Object body) {
        return as(token).body(body).post("/api/restaurants/{id}/menu/items", restaurantId);
    }

    private String addOk(String name, String price) {
        return addItem(restaurantToken, restaurant, Map.of("name", name, "price", price))
                .then()
                .statusCode(201)
                .extract()
                .path("id");
    }

    // ---------- REQ-015 list ----------

    @Test
    void restaurantListIsSortedByNameAndHasLocationAndPrep() {
        // A role without a home location sees every restaurant by name (REQ-021 changes it for customers).
        Response res = as(restaurantToken).get("/api/restaurants");
        res.then()
                .statusCode(200)
                .body("items.id", hasItem(restaurant.toString()))
                .body("items.find { it.id == '" + restaurant + "' }.name", notNullValue())
                .body("items.find { it.id == '" + restaurant + "' }.lat", equalTo(12.90f))
                .body("items.find { it.id == '" + restaurant + "' }.lng", equalTo(77.60f))
                .body("items.find { it.id == '" + restaurant + "' }.default_prep_minutes", notNullValue());
        List<String> names = res.path("items.name");
        // Postgres orders by the database collation, which skips spaces and punctuation, so compare only the
        // seeded demo names (plain words) rather than every row other tests add.
        List<String> demo = names.stream().filter(n -> n.startsWith("Demo ")).toList();
        assertThat(demo).containsExactly("Demo Biryani House", "Demo Dosa Point", "Demo Pizza Corner");
    }

    @Test
    void restaurantListAllowsAnyRoleButNotAnonymous() {
        given().get("/api/restaurants").then().statusCode(401).body("code", equalTo("unauthorized"));
        as(restaurantToken).get("/api/restaurants").then().statusCode(200);
        as(token(UUID.randomUUID(), Role.RIDER)).get("/api/restaurants").then().statusCode(200);
    }

    // ---------- REQ-016 management ----------

    @Test
    void ownerAddsRenamesReprices_andItemShowsInBothMenus() {
        Response created = addItem(restaurantToken, restaurant, Map.of("name", "  Paneer Tikka  ", "price", "180.5"));
        created.then()
                .statusCode(201)
                .header(
                        "Location",
                        org.hamcrest.Matchers.matchesPattern("/api/restaurants/[0-9a-f-]{36}/menu/items/[0-9a-f-]{36}"))
                .body("name", equalTo("Paneer Tikka"))
                .body("price", equalTo(180.50f))
                .body("available", equalTo(true));
        String id = created.path("id");

        as(restaurantToken)
                .body(Map.of("name", "Paneer Tikka Masala", "price", "190"))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, id)
                .then()
                .statusCode(200)
                .body("name", equalTo("Paneer Tikka Masala"))
                .body("price", equalTo(190.00f));

        as(customerToken)
                .get("/api/restaurants/{id}/menu", restaurant)
                .then()
                .statusCode(200)
                .body("items.name", hasItem("Paneer Tikka Masala"));
        as(restaurantToken)
                .get("/api/restaurants/{id}/menu/items", restaurant)
                .then()
                .statusCode(200)
                .body("items.name", hasItem("Paneer Tikka Masala"));
    }

    @Test
    void hiddenItemIsOnlyInOwnersListAndCanBeShownAgain() {
        String id = addOk("Hidden Soup", "99");
        as(restaurantToken)
                .body(Map.of("available", false))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, id)
                .then()
                .statusCode(200)
                .body("available", equalTo(false));

        as(customerToken)
                .get("/api/restaurants/{id}/menu", restaurant)
                .then()
                .statusCode(200)
                .body("items.name", not(hasItem("Hidden Soup")))
                .body("items", hasSize(3));
        as(restaurantToken)
                .get("/api/restaurants/{id}/menu/items", restaurant)
                .then()
                .body("items.find { it.name == 'Hidden Soup' }.available", equalTo(false));

        as(restaurantToken)
                .body(Map.of("available", true))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, id)
                .then()
                .statusCode(200);
        as(customerToken)
                .get("/api/restaurants/{id}/menu", restaurant)
                .then()
                .body("items.name", hasItem("Hidden Soup"));
    }

    // ---------- AC-016.1 ownership ----------

    @Test
    void anotherRestaurantOrOtherRolesGet403() {
        String id = addOk("Mine", "50");
        as(otherToken)
                .body(Map.of("price", "1"))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, id)
                .then()
                .statusCode(403)
                .contentType("application/problem+json")
                .body("code", equalTo("forbidden"));
        addItem(otherToken, restaurant, Map.of("name", "Intruder", "price", "5"))
                .then()
                .statusCode(403);
        as(otherToken)
                .get("/api/restaurants/{id}/menu/items", restaurant)
                .then()
                .statusCode(403);
        as(customerToken)
                .get("/api/restaurants/{id}/menu/items", restaurant)
                .then()
                .statusCode(403);
        as(token(UUID.randomUUID(), Role.ADMIN))
                .get("/api/restaurants/{id}/menu/items", restaurant)
                .then()
                .statusCode(403);
        assertThat(jdbc.sql("SELECT price FROM menu_item WHERE id = :id")
                        .param("id", UUID.fromString(id))
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("50");
    }

    @Test
    void anonymousIs401_unknownRestaurantAndForeignItemAre404() {
        given().contentType(ContentType.JSON)
                .body(Map.of("name", "x", "price", "1"))
                .post("/api/restaurants/{r}/menu/items", restaurant)
                .then()
                .statusCode(401);

        as(restaurantToken)
                .get("/api/restaurants/{id}/menu/items", UUID.randomUUID())
                .then()
                .statusCode(404);

        String foreign = addItem(otherToken, other, Map.of("name", "Theirs", "price", "5"))
                .then()
                .statusCode(201)
                .extract()
                .path("id");
        // own path, someone else's item id: not found rather than a cross-tenant edit
        as(restaurantToken)
                .body(Map.of("price", "1"))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, foreign)
                .then()
                .statusCode(404);
        as(restaurantToken)
                .body(Map.of("price", "1"))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, UUID.randomUUID())
                .then()
                .statusCode(404);
    }

    // ---------- validation ----------

    @Test
    void createValidation() {
        for (Map<String, Object> bad : List.of(
                Map.<String, Object>of("price", "10"),
                Map.<String, Object>of("name", "   ", "price", "10"),
                Map.<String, Object>of("name", "x".repeat(81), "price", "10"),
                Map.<String, Object>of("name", "Ok"),
                Map.<String, Object>of("name", "Ok", "price", "0"),
                Map.<String, Object>of("name", "Ok", "price", "-1"),
                Map.<String, Object>of("name", "Ok", "price", "100000.01"),
                Map.<String, Object>of("name", "Ok", "price", "1.234"))) {
            addItem(restaurantToken, restaurant, bad)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("code", equalTo("validation-failed"));
        }
        addItem(restaurantToken, restaurant, Map.of("name", "x".repeat(80), "price", "100000"))
                .then()
                .statusCode(201);
    }

    @Test
    void updateValidation() {
        String id = addOk("Valid", "10");
        for (Map<String, Object> bad : List.of(
                Map.<String, Object>of(),
                Map.<String, Object>of("name", " "),
                Map.<String, Object>of("price", "0"),
                Map.<String, Object>of("price", "12.345"))) {
            as(restaurantToken)
                    .body(bad)
                    .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, id)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json");
        }
    }

    // ---------- AC-016.2 / AC-016.3 ordering ----------

    private Response order(Object items) {
        return given().header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", "key-" + UUID.randomUUID())
                .contentType(ContentType.JSON)
                .body(Map.of("restaurant_id", restaurant.toString(), "items", items))
                .post("/api/orders");
    }

    @Test
    void hiddenItemIsRejectedAtOrderByIdAndByNameThenAcceptedOnceShown() {
        String id = addOk("Seasonal Special", "75");
        as(restaurantToken)
                .body(Map.of("available", false))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, id)
                .then()
                .statusCode(200);

        for (Map<String, Object> line : List.<Map<String, Object>>of(
                Map.of("item_id", id, "quantity", 1), Map.of("name", "seasonal special", "quantity", 1, "price", 1))) {
            order(List.of(line))
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("code", equalTo("bad-request"));
        }

        as(restaurantToken)
                .body(Map.of("available", true))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, id)
                .then()
                .statusCode(200);
        order(List.of(Map.of("item_id", id, "quantity", 2)))
                .then()
                .statusCode(201)
                .body("total", equalTo(150.00f));
    }

    @Test
    void priceChangeDoesNotAlterAnExistingOrder() {
        String id = addOk("Price Test", "100");
        Response placed = order(List.of(Map.of("item_id", id, "quantity", 2)));
        placed.then().statusCode(201).body("total", equalTo(200.00f));
        String orderId = placed.path("id");

        as(restaurantToken)
                .body(Map.of("price", "500"))
                .patch("/api/restaurants/{r}/menu/items/{i}", restaurant, id)
                .then()
                .statusCode(200);

        as(customerToken)
                .get("/api/orders/{id}", orderId)
                .then()
                .statusCode(200)
                .body("total", equalTo(200.00f))
                .body("items[0].unit_price", equalTo(100.00f));
        order(List.of(Map.of("item_id", id, "quantity", 1)))
                .then()
                .statusCode(201)
                .body("total", equalTo(500.00f));
    }

    @Test
    void itemsNotOnTheMenuKeepTheExistingFallbackPricing() {
        order(List.of(Map.of("name", "Totally Unlisted", "quantity", 1, "price", 10)))
                .then()
                .statusCode(201)
                .body("total", equalTo(10.00f));
    }
}
