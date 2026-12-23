package com.tomatolive.dispatch.batching;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.dispatch.application.AcceptService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/** BATCHING_ENABLED=true (the default); the engine is driven by hand, so no worker or scheduler runs. */
@TestPropertySource(
        properties = {
            "app.dispatch.workers=0",
            "app.dispatch.offer-timeout-seconds=30",
            "app.rate-limit.enabled=false",
            "app.surge.interval-ms=3600000"
        })
@DisabledIfEnvironmentVariable(named = "BATCHING_ENABLED", matches = "(?i)false") // the flag-off regression run
class BatchingTests extends BatchingTestBase {

    @Autowired
    AcceptService accept;

    /** Rider takes order A (accepted); returns A's id. */
    private UUID riderAcceptsFirstOrder(UUID rider) {
        UUID a = readyOrder(CENTER, DROP);
        drain();
        UUID offer = offerOf(a);
        assertThat(offer).isNotNull();
        assertThat(batchedFlag(offer)).as("the first order is not a batch").isFalse();
        accept.accept(rider, offer);
        assertThat(route(rider)).as("one order: no route").isNull();
        return a;
    }

    @Test
    void aNearbyOrderTowardsANearbyDropIsOfferedAsABatchAndTheRouteIsWrittenOnAccept() {
        UUID rider = ridersAt(2, north(CENTER, 50)).get(0);
        UUID a = riderAcceptsFirstOrder(rider);

        UUID b = readyOrder(north(CENTER, 300), north(DROP, 400));
        drain();

        UUID offerB = offerOf(b);
        assertThat(offerB).isNotNull();
        assertThat(offerRider(offerB)).isEqualTo(rider);
        assertThat(batchedFlag(offerB)).isTrue();
        assertThat(counters(rider)).containsExactly(1, 1);
        assertThat(route(rider)).as("the route is never written at offer time").isNull();

        accept.accept(rider, offerB);

        String route = route(rider);
        assertThat(route).isNotNull();
        String[] stops = route.split(";");
        assertThat(stops).hasSize(4);
        assertThat(stops[0]).startsWith("P," + a);
        assertThat(stops[1]).startsWith("P," + b);
        assertThat(stops[2]).startsWith("D,");
        assertThat(stops[3]).startsWith("D,");
        assertThat(counters(rider)).containsExactly(2, 0);
    }

    @Test
    void aFarAwayOrderIsNotOfferedToTheLoadedRider() {
        UUID rider = ridersAt(2, north(CENTER, 50)).get(0);
        riderAcceptsFirstOrder(rider);

        // 5 km north is inside the 6 km search radius but far outside the 1 km pickup threshold
        UUID far = readyOrder(north(CENTER, 5000), DROP);
        drain();

        assertThat(offerOf(far))
                .as("no batched offer for an incompatible order")
                .isNull();
        assertThat(counters(rider)).containsExactly(1, 0);
        assertThat(jdbc.sql("SELECT last_result FROM dispatch_job WHERE order_id = :id")
                        .param("id", far)
                        .query(String.class)
                        .single())
                .contains("NO_CANDIDATES");
    }

    @Test
    void anUnloadedRiderIsStillOfferedAFarAwayOrderAndItIsNotABatch() {
        UUID busy = ridersAt(2, north(CENTER, 50)).get(0);
        riderAcceptsFirstOrder(busy);
        UUID idle = ridersAt(2, north(CENTER, 4900)).get(0);

        UUID far = readyOrder(north(CENTER, 5000), DROP);
        drain();

        UUID offer = offerOf(far);
        assertThat(offerRider(offer)).isEqualTo(idle);
        assertThat(batchedFlag(offer)).isFalse();
    }

    @Test
    void aBatchIsNeverMoreThanTwoOrdersEvenWhenCapacityIsHigher() {
        UUID rider = ridersAt(3, north(CENTER, 50)).get(0);
        riderAcceptsFirstOrder(rider);
        UUID b = readyOrder(north(CENTER, 100), DROP);
        drain();
        accept.accept(rider, offerOf(b));

        UUID c = readyOrder(north(CENTER, 120), DROP);
        drain();

        assertThat(offerOf(c)).as("a third order is out of scope").isNull();
        assertThat(counters(rider)).containsExactly(2, 0);
    }

    @Test
    void aBatchedCandidateBeatsASlightlyNearerUnloadedRiderOnlyThroughTheRankFactor() {
        // NORMAL has factor 1.0, so pure distance decides: the unloaded rider 20 m nearer wins
        UUID busy = ridersAt(2, north(CENTER, 100)).get(0);
        riderAcceptsFirstOrder(busy);
        UUID idle = ridersAt(2, north(CENTER, 20)).get(0);

        UUID b = readyOrder(CENTER, DROP);
        drain();

        assertThat(offerRider(offerOf(b))).isEqualTo(idle);
    }

    @Test
    void cancellingTheSecondOrderClearsTheRoute() {
        UUID rider = ridersAt(2, north(CENTER, 50)).get(0);
        riderAcceptsFirstOrder(rider);
        UUID b = readyOrder(north(CENTER, 300), north(DROP, 400));
        drain();
        accept.accept(rider, offerOf(b));
        assertThat(route(rider)).isNotNull();

        setStatus(b, "CANCELLED");

        assertThat(route(rider)).isNull();
        assertThat(counters(rider)).containsExactly(1, 0);
    }

    @Test
    void theSecondOrdersEtaIncludesTheFirstStop() {
        UUID rider = ridersAt(2, north(CENTER, 50)).get(0);
        UUID a = riderAcceptsFirstOrder(rider);
        UUID b = readyOrder(north(CENTER, 300), north(DROP, 400));
        drain();
        accept.accept(rider, offerOf(b));
        assertThat(route(rider)).isNotNull();

        Integer batched = etaOf(b);
        String saved = route(rider);
        redis.delete("rider:" + rider + ":route");
        Integer direct = etaOf(b);

        assertThat(batched).isNotNull();
        assertThat(direct).isNotNull();
        assertThat(batched)
                .as("through A's pickup and drop-off first, so longer than the direct ETA")
                .isGreaterThan(direct);

        // a stale route (not mentioning this order) falls back to the direct ETA
        redis.opsForValue().set("rider:" + rider + ":route", "P," + a + ",12.9,77.5;D," + a + ",12.9,77.6");
        assertThat(etaOf(b)).isEqualTo(direct);
        assertThat(saved).contains(b.toString());
    }

    /** The customer-facing ETA, over HTTP (tracking is not a type dispatch may depend on). */
    private Integer etaOf(UUID order) {
        return given().header("Authorization", "Bearer " + adminToken)
                .get("/api/orders/{id}", order)
                .then()
                .statusCode(200)
                .extract()
                .path("eta_seconds");
    }
}
