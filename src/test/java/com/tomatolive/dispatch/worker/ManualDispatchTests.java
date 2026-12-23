package com.tomatolive.dispatch.worker;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.tomatolive.order.OrderStatus;
import com.tomatolive.order.OrderStatusChanged;
import com.tomatolive.shared.security.Role;
import io.restassured.response.Response;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * No worker threads: the tests call the engine themselves and move the DB clock by editing
 * {@code run_at} and {@code expires_at}, so every step is deterministic and nothing sleeps.
 */
@TestPropertySource(properties = {"app.dispatch.workers=0", "app.dispatch.offer-timeout-seconds=30"})
class ManualDispatchTests extends DispatchTestBase {

    // --- AC-005.1: the job is enqueued in the READY transaction -------------------------------

    @Test
    void readyInsertsTheJobAndTheHttpRequestMakesNoOffer() {
        UUID order = readyOrder(CENTER);

        assertThat(jobResult(order)).isEqualTo("PENDING/-");
        assertThat(offersOf(order)).as("dispatch is not inside the request").isEmpty();
    }

    @Test
    void aRolledBackReadyTransactionLeavesNoJob() {
        UUID order = acceptedOrder(CENTER, "tdr1v");

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
                    jdbc.sql("UPDATE orders SET status = 'READY', ready_at = now() WHERE id = :id")
                            .param("id", order)
                            .update();
                    ctx.publishEvent(new OrderStatusChanged(
                            order, OrderStatus.ACCEPTED, OrderStatus.READY, null, "ADMIN", Instant.now()));
                    assertThat(jobCount(order))
                            .as("visible inside the transaction")
                            .isEqualTo(1);
                    throw new IllegalStateException("boom");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(jobCount(order)).as("rolled back with the status").isZero();
        assertThat(jdbc.sql("SELECT status FROM orders WHERE id = :id")
                        .param("id", order)
                        .query(String.class)
                        .single())
                .isEqualTo("ACCEPTED");
    }

    // --- AC-005.2 / 005.3: nearest free online rider, exact offers shape --------------------

    @Test
    void nearestFreeOnlineRiderGetsTheOffer_offlineAndFullAreSkipped() {
        var riders = ridersAt(1, north(100), north(300), north(500), north(900));
        UUID offline = riders.get(0);
        UUID full = riders.get(1);
        UUID winner = riders.get(2);
        UUID farther = riders.get(3);
        // silent for two minutes, and well past the 60 s offline rule
        redis.opsForZSet().add("presence:riders", offline.toString(), System.currentTimeMillis() - 120_000);
        jdbc.sql("UPDATE rider SET active_load = 1 WHERE id = :id")
                .param("id", full)
                .update();
        UUID order = readyOrder(CENTER);

        drain();

        assertThat(offersOf(order)).containsExactly(winner + ":PENDING");
        assertThat(counters(winner)).containsExactly(0, 1);
        assertThat(counters(farther)).containsExactly(0, 0);
        assertThat(counters(offline)).containsExactly(0, 0);
        assertThat(counters(full)).containsExactly(1, 0);
        assertThat(jobResult(order)).isEqualTo("PENDING/OFFERED");
        assertThat(recorder.created).singleElement().satisfies(e -> {
            assertThat(e.riderId()).isEqualTo(winner);
            assertThat(e.orderId()).isEqualTo(order);
            assertThat(e.attemptNo()).isEqualTo(1);
            assertThat(e.distanceM()).isBetween(450, 550);
        });

        // job run_at is the offer expiry, 30 s out, on the DB clock
        double seconds = jdbc.sql("SELECT EXTRACT(EPOCH FROM (j.run_at - clock_timestamp())) FROM dispatch_job j"
                        + " WHERE j.order_id = :id")
                .param("id", order)
                .query(Double.class)
                .single();
        assertThat(seconds).isBetween(25.0, 30.0);
        int ttl = jdbc.sql("SELECT EXTRACT(EPOCH FROM (expires_at - created_at))::int FROM offer WHERE order_id = :id")
                .param("id", order)
                .query(Integer.class)
                .single();
        assertThat(ttl).isEqualTo(30);
    }

    @Test
    void offersEndpointHasTheExactContractShape() {
        UUID rider = riderAt(north(100), 2);
        UUID other = riderAt(north(5000), 2);
        UUID order = readyOrder(CENTER);
        drain();

        Response response = given().header("Authorization", "Bearer " + token(rider, Role.RIDER))
                .get("/api/riders/{id}/offers", rider);
        response.then()
                .statusCode(200)
                .body("offers", hasSize(1))
                .body("offers[0].order_id", equalTo(order.toString()));
        assertThat(response.jsonPath().getMap("$").keySet()).containsExactly("offers");
        var item = response.jsonPath().getMap("offers[0]");
        assertThat(item.keySet()).contains("offer_id", "order_id", "expires_at");
        assertThat(UUID.fromString((String) item.get("offer_id"))).isNotNull();

        // a rider without an offer: the same shape, empty list
        given().header("Authorization", "Bearer " + token(other, Role.RIDER))
                .get("/api/riders/{id}/offers", other)
                .then()
                .statusCode(200)
                .body("offers", hasSize(0));
        // admin may read anyone's; another rider or no token may not
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/riders/{id}/offers", rider)
                .then()
                .statusCode(200)
                .body("offers", hasSize(1));
        given().header("Authorization", "Bearer " + token(other, Role.RIDER))
                .get("/api/riders/{id}/offers", rider)
                .then()
                .statusCode(403)
                .body("code", equalTo("forbidden"));
        given().get("/api/riders/{id}/offers", rider).then().statusCode(401);
    }

    @Test
    void aRiderWithAPendingOfferMayReadTheOrderOthersMayNot() {
        UUID rider = riderAt(north(100), 2);
        UUID stranger = riderAt(north(5000), 2);
        UUID order = readyOrder(CENTER);
        drain();

        given().header("Authorization", "Bearer " + token(rider, Role.RIDER))
                .get("/api/orders/{id}", order)
                .then()
                .statusCode(200)
                .body("id", equalTo(order.toString()))
                .body("status", equalTo("READY"));
        given().header("Authorization", "Bearer " + token(stranger, Role.RIDER))
                .get("/api/orders/{id}", order)
                .then()
                .statusCode(403); // T-025: an existing order a non-owner may not see is 403

        // once the offer is gone the access goes with it
        jdbc.sql("UPDATE offer SET expires_at = clock_timestamp() - interval '1 second' WHERE order_id = :id")
                .param("id", order)
                .update();
        given().header("Authorization", "Bearer " + token(rider, Role.RIDER))
                .get("/api/orders/{id}", order)
                .then()
                .statusCode(403); // T-025: an existing order a non-owner may not see is 403
    }

    // --- AC-005.5: expiry moves the order on --------------------------------------------------

    @Test
    void anExpiredOfferIsReleasedAndTheNextNearestRiderIsOffered() {
        var riders = ridersAt(2, north(100), north(400), north(900));
        UUID first = riders.get(0);
        UUID second = riders.get(1);
        UUID order = readyOrder(CENTER);
        drain();
        assertThat(offersOf(order)).containsExactly(first + ":PENDING");

        // not expired yet: a spurious wake changes nothing and waits for the expiry again
        jdbc.sql("UPDATE dispatch_job SET run_at = clock_timestamp() WHERE order_id = :id")
                .param("id", order)
                .update();
        drain();
        assertThat(offersOf(order)).containsExactly(first + ":PENDING");
        assertThat(counters(first)).containsExactly(0, 1);
        assertThat(recorder.expired).isEmpty();

        // the DB clock passes expires_at
        expireOffersOf(order);
        drain();

        assertThat(offersOf(order)).containsExactly(first + ":EXPIRED", second + ":PENDING");
        assertThat(counters(first)).as("reservation released").containsExactly(0, 0);
        assertThat(counters(second)).containsExactly(0, 1);
        assertThat(liveOfferOrders(first)).isEmpty();
        assertThat(liveOfferOrders(second)).containsExactly(order);
        assertThat(recorder.expired)
                .singleElement()
                .satisfies(e -> assertThat(e.riderId()).isEqualTo(first));
        assertThat(recorder.created).hasSize(2);
        assertThat(jdbc.sql("SELECT attempt_no FROM offer WHERE order_id = :id AND rider_id = :r")
                        .param("id", order)
                        .param("r", second)
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void aRiderWhoLetAnOfferExpireIsNotOfferedTheSameOrderAgainAndRadiusWidens() {
        // only one rider, 3 km away: found at the second radius step (4 km); never twice
        UUID rider = riderAt(north(3000), 2);
        UUID order = readyOrder(CENTER);
        drain();
        assertThat(offersOf(order)).containsExactly(rider + ":PENDING");

        expireOffersOf(order);
        drain();

        assertThat(offersOf(order)).containsExactly(rider + ":EXPIRED");
        assertThat(jobResult(order)).isEqualTo("PENDING/NO_CANDIDATES");
        assertThat(counters(rider)).containsExactly(0, 0);
    }

    @Test
    void whenEveryNearbyRiderLetItExpireTheOrderGoesBackToTheOldestOfferNotAfterFiveMinutes() {
        var riders = ridersAt(2, north(100), north(400));
        UUID first = riders.get(0);
        UUID second = riders.get(1);
        UUID order = readyOrder(CENTER);
        drain();
        expireOffersOf(order);
        drain();
        expireOffersOf(order);
        drain();

        // both were offered within the last 5 minutes: the one offered longest ago is asked again
        assertThat(offersOf(order)).containsExactly(first + ":EXPIRED", second + ":EXPIRED", first + ":PENDING");
        assertThat(counters(first)).containsExactly(0, 1);
        assertThat(counters(second)).containsExactly(0, 0);

        // and the rider of the latest offer is skipped, so a lone rider is not re-offered at once
        expireOffersOf(order);
        drain();
        assertThat(offersOf(order)).endsWith(first + ":EXPIRED", second + ":PENDING");
    }

    @Test
    void anExpiryIsItsOwnIterationAndTheReofferComesNext() {
        riderAt(north(100), 2);
        riderAt(north(400), 2);
        UUID order = readyOrder(CENTER);
        drain();
        expireOffersOf(order);

        assertThat(engine.runOnce()).isTrue();
        assertThat(offersOf(order)).as("only the expiry happened").hasSize(1).allMatch(o -> o.endsWith(":EXPIRED"));
        assertThat(recorder.expired).hasSize(1);
        assertThat(engine.runOnce()).isTrue();
        assertThat(offersOf(order)).hasSize(2);
    }

    @Test
    void aRiderBeyondTheLargestRadiusIsNeverOffered() {
        riderAt(north(8000), 2);
        UUID order = readyOrder(CENTER);
        drain();

        assertThat(offersOf(order)).isEmpty();
        assertThat(jobResult(order)).isEqualTo("PENDING/NO_CANDIDATES");
    }

    // --- AC-005.8: no riders, backoff, then an offer ------------------------------------------

    @Test
    void noRidersBacksOffThenOffersOnceARiderAppears() {
        UUID order = readyOrder(CENTER);
        assertThat(engine.runOnce()).isTrue();
        assertThat(engine.runOnce()).as("not due again yet").isFalse();

        assertThat(jobResult(order)).isEqualTo("PENDING/NO_CANDIDATES");
        assertThat(statusOf(order)).as("never dropped").isEqualTo("READY");

        // backoff 1, 2, 4, 8 s and then the 10 s cap
        int[] expected = {1, 2, 4, 8, 10, 10};
        for (int i = 0; i < expected.length; i++) {
            double secondsAhead = secondsUntilRun(order);
            assertThat(secondsAhead)
                    .as("backoff after attempt %d", i + 1)
                    .isBetween(expected[i] - 1.0, expected[i] + 0.0);
            makeDueNow(order);
            assertThat(engine.runOnce()).isTrue();
        }
        assertThat(jobResult(order)).isEqualTo("PENDING/NO_CANDIDATES");

        UUID rider = riderAt(north(200), 2);
        makeDueNow(order);
        drain();

        assertThat(offersOf(order)).containsExactly(rider + ":PENDING");
        assertThat(jobResult(order)).isEqualTo("PENDING/OFFERED");
        assertThat(jdbc.sql("SELECT attempts FROM dispatch_job WHERE order_id = :id")
                        .param("id", order)
                        .query(Integer.class)
                        .single())
                .as("a successful offer clears the failure count")
                .isZero();
    }

    // --- restart safety / failure handling ----------------------------------------------------

    @Test
    void aWorkerThatDiesBeforeCommitLeavesNothingAndTheJobIsProcessedLater() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);

        // "kill" the worker after it did all its work but before the commit
        tx.executeWithoutResult(s -> {
            assertThat(engine.runOnce()).isTrue();
            assertThat(offersOf(order))
                    .as("visible inside the doomed transaction")
                    .hasSize(1);
            s.setRollbackOnly();
        });

        assertThat(offersOf(order)).isEmpty();
        assertThat(counters(rider)).as("reservation rolled back too").containsExactly(0, 0);
        assertThat(jobResult(order)).isEqualTo("PENDING/-");

        drain();

        assertThat(offersOf(order)).containsExactly(rider + ":PENDING");
        assertThat(counters(rider)).containsExactly(0, 1);
    }

    @Test
    void aBadJobIsRescheduledWithBackoffAndDoesNotBlockOthersOrKillTheCaller() {
        UUID rider = riderAt(north(100), 2);
        UUID poison = acceptedOrder(CENTER, POISON_CELL);
        markReady(poison);
        UUID good = readyOrder(CENTER);

        drain(); // must not throw

        assertThat(jobResult(poison)).isEqualTo("PENDING/ERROR");
        assertThat(secondsUntilRun(poison)).isBetween(0.0, 1.0);
        assertThat(offersOf(poison)).isEmpty();
        assertThat(offersOf(good)).containsExactly(rider + ":PENDING");
        assertThat(counters(rider)).as("the failed attempt reserved nothing").containsExactly(0, 1);
    }

    @Test
    void anOrderThatIsNoLongerReadyClosesItsJobAndWithdrawsAStrayOffer() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);
        drain();
        assertThat(counters(rider)).containsExactly(0, 1);

        // cancelled without the (T-012) cancel listener having run: the worker cleans up
        jdbc.sql("UPDATE orders SET status = 'CANCELLED', cancelled_at = now() WHERE id = :id")
                .param("id", order)
                .update();
        makeDueNow(order);
        drain();

        assertThat(jobResult(order)).isEqualTo("DONE/ORDER_CLOSED");
        assertThat(offersOf(order)).containsExactly(rider + ":WITHDRAWN");
        assertThat(counters(rider)).containsExactly(0, 0);
    }

    // --- stats ---------------------------------------------------------------------------------

    @Test
    void statsAreCleanAndCountRealViolations() {
        var riders = ridersAt(2, north(100), north(200));
        UUID order = readyOrder(CENTER);
        drain();

        statsRequest(adminToken)
                .then()
                .statusCode(200)
                .body("jobs_pending", equalTo(1))
                .body("offers_pending", equalTo(1))
                .body("double_assignments", equalTo(0))
                .body("riders_over_capacity", equalTo(0));
        given().header("Authorization", "Bearer " + token(riders.get(0), Role.RIDER))
                .get("/api/admin/dispatch/stats")
                .then()
                .statusCode(403);

        // seed corrupt data the constraints still allow: two live assignments (ACTIVE + COMPLETED)
        UUID a = insertOffer(order, riders.get(0), "ACCEPTED");
        UUID b = insertOffer(order, riders.get(1), "ACCEPTED");
        jdbc.sql("UPDATE orders SET rider_id = :r WHERE id = :id")
                .param("r", riders.get(0))
                .param("id", order)
                .update();
        insertAssignment(order, riders.get(0), a, "ACTIVE");
        insertAssignment(order, riders.get(1), b, "COMPLETED");
        // rider 0 carries its ACTIVE assignment correctly; rider 1 claims a load but has no ACTIVE assignment
        jdbc.sql("UPDATE rider SET active_load = 1, pending_offers = 0 WHERE id IN (:a, :b)")
                .param("a", riders.get(0))
                .param("b", riders.get(1))
                .update();

        statsRequest(adminToken)
                .then()
                .statusCode(200)
                .body("double_assignments", equalTo(1))
                .body("riders_over_capacity", equalTo(1));
    }

    @Test
    void timeToOfferIsReportedOnceOffersExist() {
        riderAt(north(100), 2);
        readyOrder(CENTER);
        drain();

        statsRequest(adminToken)
                .then()
                .statusCode(200)
                .body("time_to_offer_p50_ms", org.hamcrest.Matchers.notNullValue())
                .body("time_to_offer_p95_ms", org.hamcrest.Matchers.notNullValue());
    }

    // --- helpers -------------------------------------------------------------------------------

    private Response statsRequest(String bearer) {
        return given().header("Authorization", "Bearer " + bearer).get("/api/admin/dispatch/stats");
    }

    private void expireOffersOf(UUID order) {
        jdbc.sql("UPDATE offer SET expires_at = clock_timestamp() - interval '1 second'"
                        + " WHERE order_id = :id AND status = 'PENDING'")
                .param("id", order)
                .update();
        makeDueNow(order);
    }

    private void makeDueNow(UUID order) {
        jdbc.sql("UPDATE dispatch_job SET run_at = clock_timestamp() - interval '1 millisecond'"
                        + " WHERE order_id = :id")
                .param("id", order)
                .update();
    }

    private double secondsUntilRun(UUID order) {
        return jdbc.sql("SELECT EXTRACT(EPOCH FROM (run_at - clock_timestamp())) FROM dispatch_job"
                        + " WHERE order_id = :id")
                .param("id", order)
                .query(Double.class)
                .single();
    }

    private String statusOf(UUID order) {
        return jdbc.sql("SELECT status FROM orders WHERE id = :id")
                .param("id", order)
                .query(String.class)
                .single();
    }

    private UUID insertOffer(UUID order, UUID rider, String status) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO offer (id, order_id, rider_id, status, expires_at)
                VALUES (:id, :o, :r, :s, clock_timestamp() + interval '1 hour')
                """)
                .param("id", id)
                .param("o", order)
                .param("r", rider)
                .param("s", status)
                .update();
        return id;
    }

    private void insertAssignment(UUID order, UUID rider, UUID offer, String status) {
        jdbc.sql("INSERT INTO assignment (order_id, rider_id, offer_id, status) VALUES (:o, :r, :f, :s)")
                .param("o", order)
                .param("r", rider)
                .param("f", offer)
                .param("s", status)
                .update();
    }
}
