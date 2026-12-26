package com.tomatolive.eval;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.rider.RiderLocator;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The evaluator depends on this endpoint byte for byte, so the shape is asserted on a JSON tree. */
class EvalActorsIntegrationTests extends IntegrationTest {

    static final double LAT = 12.9716;
    static final double LNG = 77.5946;

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper mapper;

    @Autowired
    org.springframework.context.ApplicationContext ctx;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
    }

    Response create(Object body) {
        return given().contentType(ContentType.JSON).body(body).post("/api/eval/actors");
    }

    static Map<String, Object> body(int riders, int restaurants, int customers) {
        return Map.of(
                "riders", riders,
                "restaurants", restaurants,
                "customers", customers,
                "near", Map.of("lat", LAT, "lng", LNG),
                "rider_capacity", 2);
    }

    static Set<String> keys(JsonNode n) {
        Set<String> s = new HashSet<>();
        s.addAll(n.propertyNames());
        return s;
    }

    @Test
    void responseHasExactlyTheSpecifiedShape() throws Exception {
        Response res = create(body(3, 2, 4));
        assertThat(res.statusCode()).isEqualTo(200);
        JsonNode root = mapper.readTree(res.asString());

        assertThat(keys(root)).containsExactlyInAnyOrder("riders", "restaurants", "customers");
        assertThat(root.get("riders")).hasSize(3);
        assertThat(root.get("restaurants")).hasSize(2);
        assertThat(root.get("customers")).hasSize(4);
        for (JsonNode r : root.get("riders")) {
            assertThat(keys(r)).containsExactlyInAnyOrder("id", "token", "capacity");
            assertThat(r.get("id").isTextual()).isTrue();
            UUID.fromString(r.get("id").asText());
            assertThat(r.get("token").asText()).isNotBlank();
            assertThat(r.get("capacity").isInt()).isTrue();
            assertThat(r.get("capacity").asInt()).isEqualTo(2);
        }
        for (String k : List.of("restaurants", "customers")) {
            for (JsonNode a : root.get(k)) {
                assertThat(keys(a)).containsExactlyInAnyOrder("id", "token");
                UUID.fromString(a.get("id").asText());
                assertThat(a.get("token").asText()).isNotBlank();
            }
        }
    }

    @Test
    void emptyCountsGiveEmptyArraysAndCapacityIsHonoured() throws Exception {
        JsonNode empty = mapper.readTree(create(body(0, 0, 0)).asString());
        assertThat(empty.get("riders").isArray()).isTrue();
        assertThat(empty.get("riders")).isEmpty();
        assertThat(empty.get("restaurants")).isEmpty();
        assertThat(empty.get("customers")).isEmpty();

        Map<String, Object> b = new java.util.HashMap<>(body(1, 0, 0));
        b.put("rider_capacity", 5);
        JsonNode r = mapper.readTree(create(b).asString());
        assertThat(r.get("riders").get(0).get("capacity").asInt()).isEqualTo(5);
        UUID id = UUID.fromString(r.get("riders").get(0).get("id").asText());
        assertThat(jdbc.sql("SELECT capacity FROM rider WHERE id = :id")
                        .param("id", id)
                        .query(Integer.class)
                        .single())
                .isEqualTo(5);
    }

    @Test
    void capacityDefaultsToTwoAndCountsDefaultToZero() throws Exception {
        JsonNode r = mapper.readTree(create(Map.of("riders", 1, "near", Map.of("lat", LAT, "lng", LNG)))
                .asString());
        assertThat(r.get("riders").get(0).get("capacity").asInt()).isEqualTo(2);
        assertThat(r.get("customers")).isEmpty();
    }

    @Test
    void tokensWorkImmediately() throws Exception {
        JsonNode root = mapper.readTree(create(body(1, 1, 1)).asString());
        JsonNode rider = root.get("riders").get(0);
        UUID restaurant =
                UUID.fromString(root.get("restaurants").get(0).get("id").asText());
        String customerToken = root.get("customers").get(0).get("token").asText();
        UUID menuItem = jdbc.sql("SELECT id FROM menu_item WHERE restaurant_id = :r LIMIT 1")
                .param("r", restaurant)
                .query(UUID.class)
                .single();

        Response order = given().header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", "eval-" + UUID.randomUUID())
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "restaurant_id",
                        restaurant.toString(),
                        "items",
                        List.of(Map.of("item_id", menuItem.toString(), "quantity", 1))))
                .post("/api/orders");
        assertThat(order.statusCode()).isEqualTo(201);

        Response ping = given().header(
                        "Authorization", "Bearer " + rider.get("token").asText())
                .contentType(ContentType.JSON)
                .body(Map.of("lat", LAT, "lng", LNG))
                .post("/api/riders/" + rider.get("id").asText() + "/location");
        assertThat(ping.statusCode()).isEqualTo(202);
    }

    @Test
    void ridersAreOnlineAtOnceWithoutAPing() throws Exception {
        JsonNode root = mapper.readTree(create(body(10, 0, 0)).asString());
        Set<UUID> created = new HashSet<>();
        root.get("riders").forEach(r -> created.add(UUID.fromString(r.get("id").asText())));

        List<UUID> found = new ArrayList<>();
        ctx.getBean(RiderLocator.class)
                .nearbyOnline(new GeoPoint(LAT, LNG), 3000, 5000)
                .forEach(n -> found.add(n.riderId()));
        assertThat(found).containsAll(created);
    }

    @Test
    void invalidInputIsRejectedWithProblemDetails() {
        Map<String, Object> near = Map.of("lat", LAT, "lng", LNG);
        List<Map<String, Object>> bad = List.of(
                Map.of("riders", -1, "near", near),
                Map.of("riders", 501, "near", near),
                Map.of("customers", -3, "near", near),
                Map.of("riders", 1, "rider_capacity", 0, "near", near),
                Map.of("riders", 1, "rider_capacity", 11, "near", near),
                Map.of("riders", 1),
                Map.of("riders", 1, "near", Map.of("lat", LAT)),
                Map.of("riders", 1, "near", Map.of("lat", 200, "lng", 10)));
        for (Map<String, Object> b : bad) {
            Response res = create(b);
            assertThat(res.statusCode()).as(b.toString()).isEqualTo(400);
            assertThat(res.contentType()).contains("application/problem+json");
            assertThat((String) res.path("code")).isEqualTo("validation-failed");
        }
        Response garbage =
                given().contentType(ContentType.JSON).body("{not json").post("/api/eval/actors");
        assertThat(garbage.statusCode()).isEqualTo(400);
    }

    @Test
    void bulkRequestIsFast() {
        long t0 = System.nanoTime();
        Response res = create(body(100, 50, 100));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(ms).as("100 riders + 50 restaurants + 100 customers").isLessThan(3000);
    }

    @Test
    void evalActorsNeedNoApproval() {
        create(body(2, 2, 0)).then().statusCode(200);
        for (String table : List.of("rider", "restaurant")) {
            assertThat(jdbc.sql("SELECT count(*) FROM " + table + " WHERE approval_status <> 'APPROVED'")
                            .query(Integer.class)
                            .single())
                    .isZero();
        }
    }
}
