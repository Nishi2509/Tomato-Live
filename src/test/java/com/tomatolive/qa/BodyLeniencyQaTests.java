package com.tomatolive.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Plausible evaluator body shapes for POST /api/orders and /status (Architecture risk #1). The
 * order brief gives no body schema, so each variant is a separate test: a failing one is a
 * contract-mismatch finding. "RID" is replaced by an eval restaurant id.
 */
class BodyLeniencyQaTests extends QaSupport {

    static Stream<Arguments> orderBodies() {
        String uuid = "\"" + UUID.randomUUID() + "\"";
        return Stream.of(
                Arguments.of(
                        "snake_case menu_item_id+price",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"menu_item_id\":" + uuid
                                + ",\"quantity\":2,\"price\":150}]}"),
                Arguments.of(
                        "item_id, no price",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid + ",\"quantity\":1}]}"),
                Arguments.of(
                        "camelCase keys",
                        "{\"restaurantId\":\"RID\",\"items\":[{\"menuItemId\":" + uuid
                                + ",\"quantity\":2,\"unitPrice\":99.5}]}"),
                Arguments.of(
                        "quantity and price as strings",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":\"2\",\"price\":\"150.50\"}]}"),
                Arguments.of(
                        "name based item",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"name\":\"Margherita\",\"quantity\":1,\"price\":250}]}"),
                Arguments.of(
                        "item with qty and id",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"id\":" + uuid + ",\"qty\":3}]}"),
                Arguments.of(
                        "delivery object",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":100}],\"delivery\":{\"lat\":12.97,\"lng\":77.59}}"),
                Arguments.of(
                        "delivery_address object",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":100}],\"delivery_address\":{\"lat\":12.97,\"lng\":77.59}}"),
                Arguments.of(
                        "delivery_location latitude/longitude",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":100}],\"delivery_location\":{\"latitude\":12.97,\"longitude\":77.59}}"),
                Arguments.of(
                        "top-level lat/lng",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":100}],\"lat\":12.97,\"lng\":77.59}"),
                Arguments.of(
                        "location object (unaliased)",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":100}],\"location\":{\"lat\":12.97,\"lng\":77.59}}"),
                Arguments.of(
                        "delivery as address string",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":100}],\"delivery\":\"12 MG Road\"}"),
                Arguments.of(
                        "delivery_address as string",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":100}],\"delivery_address\":\"12 MG Road\"}"),
                Arguments.of(
                        "extra fields customer_id, payment_method, total",
                        "{\"customer_id\":\"x\",\"payment_method\":\"card\",\"total\":5,\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":"
                                + uuid + ",\"quantity\":1,\"price\":100}]}"),
                Arguments.of(
                        "null price and null delivery",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":null}],\"delivery\":null}"),
                Arguments.of(
                        "restaurant nested object",
                        "{\"restaurant\":{\"id\":\"RID\"},\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price\":100}]}"),
                Arguments.of(
                        "price_cents style (unknown field)",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid
                                + ",\"quantity\":1,\"price_cents\":10000}]}"),
                Arguments.of("items as plain id strings", "{\"restaurant_id\":\"RID\",\"items\":[" + uuid + "]}"),
                Arguments.of(
                        "no quantity (defaults to 1)",
                        "{\"restaurant_id\":\"RID\",\"items\":[{\"item_id\":" + uuid + ",\"price\":100}]}"));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("orderBodies")
    void createOrderVariantIsAccepted(String name, String template) {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String json = template.replace("RID", restaurant.id());
        Response r = RestAssured.given()
                .header("Authorization", "Bearer " + customer.token())
                .header("Idempotency-Key", "qa-" + UUID.randomUUID())
                .contentType(ContentType.JSON)
                .body(json)
                .post("/api/orders");
        assertThat(r.statusCode()).as("%s -> %s", name, r.asString()).isEqualTo(201);
        assertThat((String) r.path("status")).isEqualTo("PLACED");
        assertThat(((Number) r.path("total")).doubleValue()).isGreaterThan(0.0);
    }

    @Test
    void lowerCaseIdempotencyHeaderAndJsonCharsetContentTypeWork() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        RestAssured.given()
                .header("Authorization", "Bearer " + customer.token())
                .header("idempotency-key", "qa-" + UUID.randomUUID())
                .contentType("application/json; charset=utf-8")
                .body("{\"restaurant_id\":\"" + restaurant.id()
                        + "\",\"items\":[{\"name\":\"x\",\"quantity\":1,\"price\":10}]}")
                .post("/api/orders")
                .then()
                .statusCode(201);
    }

    @ParameterizedTest(name = "status body {0}")
    @MethodSource("statusBodies")
    void statusBodyVariantIsAccepted(String json, String expected) {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);
        pay(id).then().statusCode(200);
        Response r = as(restaurant.token()).body(json).post("/api/orders/" + id + "/status");
        assertThat(r.statusCode()).as("%s -> %s", json, r.asString()).isEqualTo(200);
        assertThat((String) r.path("status")).isEqualTo(expected);
    }

    static Stream<Arguments> statusBodies() {
        return Stream.of(
                Arguments.of("{\"status\":\"ACCEPTED\"}", "ACCEPTED"),
                Arguments.of("{\"status\":\"accepted\"}", "ACCEPTED"),
                Arguments.of("{\"status\":\"Accepted\"}", "ACCEPTED"),
                Arguments.of("{\"to\":\"ACCEPTED\"}", "ACCEPTED"),
                Arguments.of("{\"new_status\":\"ACCEPTED\"}", "ACCEPTED"),
                Arguments.of("{\"newStatus\":\"ACCEPTED\"}", "ACCEPTED"),
                Arguments.of("{\"state\":\"ACCEPTED\"}", "ACCEPTED"),
                Arguments.of("{\"order_status\":\"ACCEPTED\"}", "ACCEPTED"),
                Arguments.of("{\"status\":\"ACCEPTED\",\"extra\":1}", "ACCEPTED"),
                Arguments.of("{\"status\":\" ACCEPTED \"}", "ACCEPTED"));
    }

    @Test
    void emptyOrUnknownStatusIs400WithFieldErrors() {
        Actor customer = actors.customers().get(0);
        Actor restaurant = actors.restaurants().get(0);
        String id = placeOk(customer, restaurant);
        for (String body : new String[] {"{}", "{\"status\":\"\"}", "{\"status\":\"FLYING\"}", "{\"status\":5}"}) {
            as(restaurant.token())
                    .body(body)
                    .post("/api/orders/" + id + "/status")
                    .then()
                    .statusCode(400)
                    .body("status", equalTo(400));
        }
        as(restaurant.token()).post("/api/orders/" + id + "/status").then().statusCode(400);
    }
}
