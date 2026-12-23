package com.tomatolive.order;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** T-024 over HTTP: hostile or odd order and status bodies never give a 5xx. */
@TestPropertySource(properties = "app.demo-seed=true")
class OrderInputHardeningIntegrationTests extends IntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationContext ctx;

    UUID restaurant;
    String customerToken;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        restaurant = jdbc.sql("SELECT id FROM restaurant WHERE name = 'Demo Biryani House'")
                .query(UUID.class)
                .single();
        UUID customer = tx.execute(
                        s -> ctx.getBean(ActorProvisioning.class).createCustomers(List.of(new GeoPoint(12.93, 77.62))))
                .get(0);
        customerToken = ctx.getBean(TokenIssuer.class).issue(customer, Role.CUSTOMER);
    }

    private Response post(String key, String json) {
        return given().header("Authorization", "Bearer " + customerToken)
                .header("Idempotency-Key", key)
                .contentType(ContentType.JSON)
                .body(json)
                .post("/api/orders");
    }

    private Response post(String json) {
        return post("k-" + UUID.randomUUID(), json);
    }

    private String order(String restaurantPart, String itemsPart) {
        return "{" + restaurantPart + ",\"items\":" + itemsPart + "}";
    }

    private String rid() {
        return "\"restaurant_id\":\"" + restaurant + "\"";
    }

    private void assertStatus(Response r, int expected) {
        assertThat(r.statusCode()).as(r.asString()).isEqualTo(expected);
    }

    // ---------- control characters ----------

    @Test
    void nulInItemIdIs400ForBothItemShapes() {
        Response stringItem = post(order(rid(), "[\"a\\u0000b\"]"));
        assertStatus(stringItem, 400);
        assertThat(stringItem.asString()).contains("items[0].item_id");
        assertStatus(post(order(rid(), "[{\"item_id\":\"a\\u0000b\",\"quantity\":1}]")), 400);
        assertStatus(post(order(rid(), "[{\"menu_item_id\":\"a\\u0007b\"}]")), 400);
    }

    @Test
    void nulInNameAndNotesIs400() {
        assertStatus(post(order(rid(), "[{\"name\":\"bad\\u0000name\",\"quantity\":1}]")), 400);
        assertStatus(post("{" + rid() + ",\"notes\":\"x\\u0000y\",\"items\":[{\"name\":\"a\"}]}"), 400);
    }

    @Test
    void controlCharacterInStatusReasonIs400() {
        Response placed = post(order(rid(), "[{\"name\":\"Raita\",\"quantity\":1}]"));
        assertStatus(placed, 201);
        String id = placed.path("id");
        Response r = given().header("Authorization", "Bearer " + customerToken)
                .contentType(ContentType.JSON)
                .body("{\"status\":\"CANCELLED\",\"reason\":\"bad\\u0000reason\"}")
                .post("/api/orders/{id}/status", id);
        assertStatus(r, 400);
        assertThat(r.asString()).contains("reason");
    }

    // ---------- quantity ----------

    @ParameterizedTest
    @ValueSource(strings = {"1e30", "\"1e30\"", "2.5", "\"2.5\"", "1e400"})
    void hugeOrFractionalQuantityIs400(String quantity) {
        assertStatus(post(order(rid(), "[{\"name\":\"a\",\"quantity\":" + quantity + "}]")), 400);
    }

    // ---------- shapes ----------

    @ParameterizedTest
    @ValueSource(strings = {"[1]", "[\"x\"]", "7", "\"" + "11111111-1111-1111-1111-111111111111" + "\""})
    void restaurantOfAnOddShapeIsNeverA5xx(String restaurantValue) {
        int status = post(order("\"restaurant\":" + restaurantValue, "[{\"name\":\"a\"}]"))
                .statusCode();
        assertThat(status).isIn(400, 404);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"not-an-array\"", "5", "{\"a\":1}", "[null]", "[[1]]", "[[]]", "[true]", "[7]"})
    void itemsOfAnOddShapeIs400(String items) {
        assertStatus(post(order(rid(), items)), 400);
    }

    @Test
    void deepNestingIsNever5xx() {
        String deep = "{\"a\":".repeat(50) + "1" + "}".repeat(50);
        assertThat(post("{" + rid() + ",\"extra\":" + deep + ",\"items\":[{\"name\":\"a\"}]}")
                        .statusCode())
                .isLessThan(500);
        assertThat(post(order(rid(), "[" + deep + "]")).statusCode()).isLessThan(500);
        String deepArray = "[".repeat(50) + "1" + "]".repeat(50);
        assertThat(post(order(rid(), deepArray)).statusCode()).isLessThan(500);
    }

    // ---------- idempotency with aliases ----------

    @Test
    void aliasShapedBodyReplaysExactlyUnderTheSameKey() {
        String key = "k-" + UUID.randomUUID();
        String body = "{\"restaurant\":{\"id\":\"" + restaurant + "\"},\"delivery\":\"12 MG Road\",\"items\":[\""
                + UUID.randomUUID() + "\"]}";
        Response first = post(key, body);
        Response second = post(key, body);
        assertStatus(first, 201);
        assertStatus(second, 201);
        assertThat(second.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(second.asString()).isEqualTo(first.asString());
        assertThat(second.header("Location")).isEqualTo(first.header("Location"));
    }
}
