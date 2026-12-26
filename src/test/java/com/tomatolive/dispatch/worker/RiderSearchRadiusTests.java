package com.tomatolive.dispatch.worker;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.http.ContentType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** AC-022.1: the engine searches with the admin's radius steps from the next dispatch attempt on. */
@TestPropertySource(properties = {"app.dispatch.workers=0", "app.dispatch.offer-timeout-seconds=30"})
class RiderSearchRadiusTests extends DispatchTestBase {

    /** The context and its database are shared with other classes: back to the default steps, no rows left. */
    @AfterEach
    void restoreDefaultSteps() {
        putSteps(2, 4, 6);
        jdbc.sql("DELETE FROM app_setting").update();
    }

    @Test
    void aRiderThreeKilometresAwayIsOfferedOnlyOnceAStepReachesThem() {
        putSteps(1);
        UUID rider = riderAt(north(3000), 2);
        UUID order = readyOrder(CENTER);
        // no worker threads: this call is what processes the job
        assertThat(engine.runOnce()).isTrue();
        assertThat(jobResult(order)).isEqualTo("PENDING/NO_CANDIDATES");
        assertThat(offersOf(order)).isEmpty();

        putSteps(2, 4);
        jdbc.sql("UPDATE dispatch_job SET run_at = now() WHERE order_id = :id")
                .param("id", order)
                .update();
        drain();

        assertThat(offersOf(order)).containsExactly(rider + ":PENDING");
    }

    private void putSteps(Integer... km) {
        given().header("Authorization", "Bearer " + adminToken)
                .contentType(ContentType.JSON)
                .body(Map.of("radius_steps_km", List.of(km)))
                .put("/api/admin/settings/dispatch")
                .then()
                .statusCode(200);
    }
}
