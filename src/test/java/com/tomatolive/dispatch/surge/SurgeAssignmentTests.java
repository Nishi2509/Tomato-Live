package com.tomatolive.dispatch.surge;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.tomatolive.shared.security.Role;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

/** SURGE_ENABLED=true (the default); the calculator is run by hand so the tests are deterministic. */
@TestPropertySource(
        properties = {
            "app.dispatch.workers=0",
            "app.dispatch.offer-timeout-seconds=30",
            "app.rate-limit.enabled=false",
            "app.surge.interval-ms=3600000"
        })
class SurgeAssignmentTests extends SurgeTestBase {

    @Autowired
    SurgeCalculator calculator;

    @Autowired
    SurgeQueries queries;

    /** The calculator's hysteresis memory outlives a test (shared context): forget it so each test starts NORMAL. */
    @BeforeEach
    void forgetHysteresis() {
        ((java.util.Map<?, ?>) ReflectionTestUtils.getField(calculator, "states")).clear();
    }

    @Test
    void tenReadyOrdersAndTwoRidersInOneCellIsSurge() {
        ridersAt(2, north(100), north(300));
        for (int i = 0; i < 10; i++) {
            readyOrder(CENTER);
        }

        calculator.run();

        assertThat(queries.levelOf(CELL)).isEqualTo(SurgeLevel.SURGE);
        assertThat(redis.getExpire("surge:cell:" + CELL)).as("TTL seconds").isBetween(1L, 30L);
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/admin/surge")
                .then()
                .statusCode(200)
                .body("cells", hasSize(1))
                .body("cells[0].cell", equalTo(CELL))
                .body("cells[0].level", equalTo("SURGE"))
                .body("cells[0].ratio", equalTo(2.5f))
                .body("cells[0].demand", equalTo(10.0f))
                .body("cells[0].supply", equalTo(4));
    }

    @Test
    void adminEndpointIsAdminOnly() {
        given().get("/api/admin/surge").then().statusCode(401);
        given().header("Authorization", "Bearer " + token(UUID.randomUUID(), Role.RIDER))
                .get("/api/admin/surge")
                .then()
                .statusCode(403);
    }

    @Test
    void quietCellsListNothing() {
        calculator.run();
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/admin/surge")
                .then()
                .statusCode(200)
                .body("cells", empty());
    }

    @Test
    void withoutSurgeARiderBeyondTheNormalRadiusGetsNoOffer() {
        UUID rider = ridersAt(2, north(8000)).get(0);
        UUID a = readyOrder(CENTER);
        readyOrder(CENTER);

        drain(); // the calculator has not run: level NORMAL, radii 2, 4, 6 km

        assertThat(offersOf(a)).isEmpty();
        assertThat(rider).isNotNull();
    }

    @Test
    void surgeWidensTheRadiusSoARiderOutsideTheNormalRadiusGetsAnOffer() {
        UUID rider = ridersAt(2, north(8000)).get(0);
        UUID a = readyOrder(CENTER);
        UUID b = readyOrder(CENTER);

        calculator.run(); // demand 2, supply 0 (the rider stands in another cell) -> ratio 2.0
        assertThat(queries.levelOf(CELL)).isEqualTo(SurgeLevel.SURGE);
        drain();

        List<String> offers = new java.util.ArrayList<>(offersOf(a));
        offers.addAll(offersOf(b));
        assertThat(offers).containsExactly(rider + ":SURGE", rider + ":SURGE");
    }

    @Test
    void surgeWidensTheAdminSetStepsNotTheConfiguredDefaults() {
        putSteps(1);
        try {
            ridersAt(2, north(5000)); // inside the widened default steps, outside the widened admin step
            UUID a = readyOrder(CENTER);
            UUID b = readyOrder(CENTER);
            calculator.run();
            assertThat(queries.levelOf(CELL)).isEqualTo(SurgeLevel.SURGE);
            drain();
            assertThat(offersOf(a)).isEmpty();
            assertThat(offersOf(b)).isEmpty();

            UUID near = ridersAt(2, north(3500)).get(0); // beyond 1 km, inside the 4 km SURGE minimum
            jdbc.sql("UPDATE dispatch_job SET run_at = now() WHERE status = 'PENDING'")
                    .update();
            drain();

            assertThat(offersOf(a)).containsExactly(near + ":SURGE");
            assertThat(offersOf(b)).containsExactly(near + ":SURGE");
        } finally {
            // the context and its database are shared: back to the default steps, no rows left
            putSteps(2, 4, 6);
            jdbc.sql("DELETE FROM app_setting").update();
        }
    }

    private void putSteps(Integer... km) {
        given().header("Authorization", "Bearer " + adminToken)
                .contentType(io.restassured.http.ContentType.JSON)
                .body(java.util.Map.of("radius_steps_km", List.of(km)))
                .put("/api/admin/settings/dispatch")
                .then()
                .statusCode(200);
    }

    @Test
    void busyWidensLessThanSurge() {
        UUID rider = ridersAt(2, north(7000)).get(0);
        UUID order = readyOrder(CENTER);

        calculator.run(); // demand 1, supply 0 -> ratio 1.0 -> BUSY (radii 3, 5, 8 km)
        assertThat(queries.levelOf(CELL)).isEqualTo(SurgeLevel.BUSY);
        drain();

        assertThat(offersOf(order)).containsExactly(rider + ":BUSY");
    }

    @Test
    void theOfferTimeoutStaysThirtySecondsUnderSurge() {
        ridersAt(2, north(100));
        UUID order = readyOrder(CENTER);
        readyOrder(CENTER);
        readyOrder(CENTER);
        readyOrder(CENTER);
        readyOrder(CENTER);

        calculator.run();
        assertThat(queries.levelOf(CELL)).isEqualTo(SurgeLevel.SURGE);
        drain();

        Double seconds = jdbc.sql("SELECT extract(epoch FROM (expires_at - created_at)) FROM offer"
                        + " WHERE surge_level = 'SURGE' LIMIT 1")
                .query(Double.class)
                .single();
        assertThat(seconds).isBetween(29.0, 31.0);
        assertThat(order).isNotNull();
    }

    @Test
    void anUnreadableRedisFallsBackToNormalAndDispatchStillOffers() {
        UUID rider = ridersAt(2, north(100)).get(0);
        UUID order = readyOrder(CENTER);
        // a garbage level in the hash must not break the lookup either
        redis.opsForHash().put("surge:cell:" + CELL, "level", "GARBAGE");

        drain();

        assertThat(offersOf(order)).containsExactly(rider + ":NORMAL");
    }
}
