package com.tomatolive.dispatch.surge;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;

import com.tomatolive.dispatch.application.CandidatePolicy;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** SURGE_ENABLED=false: the T-011 behaviour, with no calculator and the default policy. */
@TestPropertySource(
        properties = {
            "app.dispatch.workers=0",
            "app.dispatch.offer-timeout-seconds=30",
            "app.rate-limit.enabled=false",
            "app.surge.enabled=false"
        })
class SurgeDisabledTests extends SurgeTestBase {

    @Test
    void noCalculatorAndTheDefaultPolicy() {
        assertThat(ctx.getBeansOfType(SurgeCalculator.class)).isEmpty();
        assertThat(ctx.getBean(CandidatePolicy.class).getClass().getSimpleName())
                .isEqualTo("DefaultCandidatePolicy");
    }

    @Test
    void radiiStayAtTheConfiguredSteps() {
        UUID rider = ridersAt(2, north(8000)).get(0);
        UUID a = readyOrder(CENTER);
        readyOrder(CENTER);
        readyOrder(CENTER);
        readyOrder(CENTER);

        drain();

        assertThat(offersOf(a)).as("8 km is beyond the 6 km last step").isEmpty();
        assertThat(rider).isNotNull();
    }

    @Test
    void offersAreRecordedAsNormalEvenWithAStaleSurgeKey() {
        UUID rider = ridersAt(2, north(3000)).get(0);
        UUID order = readyOrder(CENTER);
        redis.opsForHash().put("surge:cell:" + CELL, "level", "SURGE");

        drain();

        assertThat(offersOf(order)).containsExactly(rider + ":NORMAL");
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/admin/surge")
                .then()
                .statusCode(200);
    }

    @Test
    void adminListIsEmptyWhenNothingWritesKeys() {
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/admin/surge")
                .then()
                .statusCode(200)
                .body("cells", empty());
    }
}
