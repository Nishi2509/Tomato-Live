package com.tomatolive.settings.internal;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.startsWith;

import com.tomatolive.shared.config.AppProperties;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** REQ-022: the admin API for the rider search radius steps. */
class DispatchSettingsIntegrationTests extends IntegrationTest {

    private static final String SETTINGS = "/api/admin/settings/dispatch";

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext ctx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DispatchSettingsService service;

    @Autowired
    AppSettingRepository repository;

    @Autowired
    AppProperties props;

    private String admin;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        admin = token(Role.ADMIN);
    }

    /** The context and its database are shared with other classes: leave the default steps and no rows behind. */
    @AfterEach
    void restore() {
        service.update(props.dispatch().radiusStepsM());
        jdbc.sql("DELETE FROM app_setting").update();
    }

    @Test
    void adminReadsTheDefaultAndChangesItWithDecimals() {
        as(admin).get(SETTINGS).then().statusCode(200).body("radius_steps_km", contains(2.0f, 4.0f, 6.0f));

        put(admin, steps(0.5, 1.25, 3, 10, 20))
                .then()
                .statusCode(200)
                .body("radius_steps_km", contains(0.5f, 1.25f, 3.0f, 10.0f, 20.0f));
        put(admin, steps(3.5)).then().statusCode(200).body("radius_steps_km", contains(3.5f));
        as(admin).get(SETTINGS).then().body("radius_steps_km", contains(3.5f));
        assertThat(service.radiusStepsMeters()).containsExactly(3500);
    }

    @Test
    void theStoredStepsSurviveAFreshReadAndWinOverConfig() {
        put(admin, steps(1, 7.5)).then().statusCode(200);

        assertThat(new DispatchSettingsService(repository, List.of(2000)).radiusStepsMeters())
                .containsExactly(1000, 7500);
    }

    @Test
    void invalidInputIsRefusedWithFieldErrorsAndChangesNothing() {
        List<Object> bodies = List.of(
                steps(),
                steps(1, 2, 3, 4, 5, 6),
                steps(0.4),
                steps(20.1),
                steps(2, -1),
                steps(4, 2),
                steps(2, 2),
                steps(2.0001, 2.0002),
                Map.of("radius_steps_km", List.of("NaN")),
                Map.of());
        for (Object body : bodies) {
            put(admin, body)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("errors[0].field", startsWith("radius_steps_km"));
        }
        put(admin, Map.of("radius_steps_km", "2,4,6")).then().statusCode(400);
        put(admin, Map.of("radius_steps_km", List.of("far"))).then().statusCode(400);
        put(admin, "{\"radius_steps_km\":[2,null]}").then().statusCode(400);
        as(admin).get(SETTINGS).then().body("radius_steps_km", contains(2.0f, 4.0f, 6.0f));
    }

    @Test
    void onlyAnAdminMayReadOrChangeIt() {
        for (Role role : List.of(Role.CUSTOMER, Role.RESTAURANT, Role.RIDER)) {
            String other = token(role);
            as(other).get(SETTINGS).then().statusCode(403);
            put(other, steps(10)).then().statusCode(403);
        }
        given().get(SETTINGS).then().statusCode(401);
        given().contentType(ContentType.JSON)
                .body(steps(10))
                .put(SETTINGS)
                .then()
                .statusCode(401);
        as(admin).get(SETTINGS).then().body("radius_steps_km", contains(2.0f, 4.0f, 6.0f));
    }

    @Test
    void theApiIsDocumented() {
        given().get("/v3/api-docs")
                .then()
                .statusCode(200)
                .body("paths.'" + SETTINGS + "'", hasKey("get"))
                .body("paths.'" + SETTINGS + "'", hasKey("put"))
                .body(
                        "paths.'" + SETTINGS + "'.put.summary",
                        equalTo("Change the rider search radius steps in km (ADMIN only)"));
    }

    private static Map<String, Object> steps(Number... km) {
        return Map.of("radius_steps_km", List.of(km));
    }

    private Response put(String token, Object body) {
        return as(token).body(body).put(SETTINGS);
    }

    private static RequestSpecification as(String token) {
        return given().header("Authorization", "Bearer " + token).contentType(ContentType.JSON);
    }

    private String token(Role role) {
        return ctx.getBean(TokenIssuer.class).issue(UUID.randomUUID(), role);
    }
}
