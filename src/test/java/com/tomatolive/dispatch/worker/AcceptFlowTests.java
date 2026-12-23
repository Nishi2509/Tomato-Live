package com.tomatolive.dispatch.worker;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.tomatolive.dispatch.RiderAssigned;
import com.tomatolive.shared.security.Role;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * T-012 behaviour, deterministic (no worker threads, the DB clock is moved by editing
 * {@code expires_at}): accept, late accept, decline, cancel and delivery side effects.
 */
@TestPropertySource(
        properties = {"app.dispatch.workers=0", "app.dispatch.offer-timeout-seconds=30", "app.rate-limit.enabled=false"
        })
class AcceptFlowTests extends DispatchTestBase {

    private UUID offerOf(UUID order) {
        return jdbc.sql("SELECT id FROM offer WHERE order_id = :id AND status = 'PENDING'")
                .param("id", order)
                .query(UUID.class)
                .single();
    }

    private ValidatableResponse accept(UUID rider, UUID offer) {
        return given().header("Authorization", "Bearer " + token(rider, Role.RIDER))
                .post("/api/riders/{id}/offers/{offer}/accept", rider, offer)
                .then();
    }

    private ValidatableResponse status(String token, UUID order, String to) {
        return given().header("Authorization", "Bearer " + token)
                .contentType(ContentType.JSON)
                .body(Map.of("status", to))
                .post("/api/orders/{id}/status", order)
                .then();
    }

    private void expireOffer(UUID order) {
        jdbc.sql("UPDATE offer SET expires_at = clock_timestamp() - interval '1 second' WHERE order_id = :id")
                .param("id", order)
                .update();
    }

    private String assignmentStatus(UUID order) {
        return jdbc.sql("SELECT string_agg(status, ',') FROM assignment WHERE order_id = :id")
                .param("id", order)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private java.util.Set<String> activeSet(UUID rider) {
        return redis.opsForSet().members("rider:" + rider + ":orders");
    }

    private void assertStatsClean() {
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/admin/dispatch/stats")
                .then()
                .statusCode(200)
                .body("double_assignments", equalTo(0))
                .body("riders_over_capacity", equalTo(0));
    }

    // --- AC-005.4 ------------------------------------------------------------------------------

    @Test
    void acceptWithinTheTimeAssignsTheRiderAndTheOrderShowsIt() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);
        drain();
        UUID offer = offerOf(order);

        accept(rider, offer)
                .statusCode(200)
                .body("offer_id", equalTo(offer.toString()))
                .body("order_id", equalTo(order.toString()))
                .body("rider_id", equalTo(rider.toString()))
                .body("status", equalTo("ACCEPTED"))
                .body("order.id", equalTo(order.toString()))
                .body("order.rider_id", equalTo(rider.toString()))
                .body("order.rider.id", equalTo(rider.toString()))
                .body("order.status", equalTo("READY"));

        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/orders/{id}", order)
                .then()
                .statusCode(200)
                .body("rider_id", equalTo(rider.toString()))
                .body("rider.id", equalTo(rider.toString()));
        given().header("Authorization", "Bearer " + token(rider, Role.RIDER))
                .get("/api/orders/{id}", order)
                .then()
                .statusCode(200);
        assertThat(assignmentStatus(order)).isEqualTo("ACTIVE");
        assertThat(offersOf(order)).containsExactly(rider + ":ACCEPTED");
        assertThat(counters(rider)).as("active_load, pending_offers").containsExactly(1, 0);
        assertThat(jobResult(order)).isEqualTo("DONE/ASSIGNED");
        assertThat(activeSet(rider)).containsExactly(order.toString());
        assertThat(liveOfferOrders(rider)).isEmpty();
        assertStatsClean();
    }

    @Test
    void anAcceptIsAnnouncedAfterTheCommit() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);
        drain();
        accept(rider, offerOf(order)).statusCode(200);
        assertThat(recorder.assigned).extracting(RiderAssigned::orderId).containsExactly(order);
        assertThat(recorder.assigned.get(0).riderId()).isEqualTo(rider);
    }

    @Test
    void aSecondAcceptOfTheSameOfferIsRejectedAndChangesNothing() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);
        drain();
        UUID offer = offerOf(order);
        accept(rider, offer).statusCode(200);

        accept(rider, offer).statusCode(409).body("code", equalTo("offer-unavailable"));

        assertThat(counters(rider)).containsExactly(1, 0);
        assertThat(assignmentStatus(order)).isEqualTo("ACTIVE");
    }

    // --- AC-005.6 ------------------------------------------------------------------------------

    @Test
    void aLateAcceptIs410AssignsNothingAndTheOrderGoesToAnotherRider() {
        var riders = ridersAt(2, north(100), north(400));
        UUID first = riders.get(0);
        UUID second = riders.get(1);
        UUID order = readyOrder(CENTER);
        drain();
        UUID offer = offerOf(order);
        expireOffer(order); // 30 s have passed, but no worker has noticed yet

        accept(first, offer).statusCode(410).body("code", equalTo("offer-expired"));

        assertThat(assignmentStatus(order)).as("no assignment").isNull();
        assertThat(offersOf(order)).containsExactly(first + ":EXPIRED");
        assertThat(counters(first)).as("the slot was released").containsExactly(0, 0);
        assertThat(recorder.expired).hasSize(1);
        assertThat(jobResult(order)).startsWith("PENDING");

        drain(); // the late accept made the job due now
        assertThat(offersOf(order)).containsExactly(first + ":EXPIRED", second + ":PENDING");
        assertThat(counters(second)).containsExactly(0, 1);

        // and a repeat of the late accept is still 410, nothing more changes
        accept(first, offer).statusCode(410);
        assertThat(counters(first)).containsExactly(0, 0);
        assertStatsClean();
    }

    // --- not the rider's offer ------------------------------------------------------------------

    @Test
    void onlyTheOfferedRiderMayAccept() {
        var riders = ridersAt(2, north(100), north(400));
        UUID offered = riders.get(0);
        UUID other = riders.get(1);
        UUID order = readyOrder(CENTER);
        drain();
        UUID offer = offerOf(order);

        // someone else's offer under their own path: 404 (it does not exist for them)
        accept(other, offer).statusCode(404).body("code", equalTo("not-found"));
        accept(offered, UUID.randomUUID()).statusCode(404);
        // someone else's path: 403, whatever the offer
        given().header("Authorization", "Bearer " + token(other, Role.RIDER))
                .post("/api/riders/{id}/offers/{offer}/accept", offered, offer)
                .then()
                .statusCode(403);
        given().header("Authorization", "Bearer " + adminToken)
                .post("/api/riders/{id}/offers/{offer}/accept", offered, offer)
                .then()
                .statusCode(403);
        given().post("/api/riders/{id}/offers/{offer}/accept", offered, offer)
                .then()
                .statusCode(401);

        assertThat(offersOf(order)).containsExactly(offered + ":PENDING");
        assertThat(counters(offered)).containsExactly(0, 1);
        assertThat(assignmentStatus(order)).isNull();
    }

    // --- decline ---------------------------------------------------------------------------------

    @Test
    void declineReleasesTheSlotAtOnceAndTheOrderIsOfferedToSomeoneElse() {
        var riders = ridersAt(2, north(100), north(400));
        UUID first = riders.get(0);
        UUID second = riders.get(1);
        UUID order = readyOrder(CENTER);
        drain();
        UUID offer = offerOf(order);

        given().header("Authorization", "Bearer " + token(first, Role.RIDER))
                .post("/api/riders/{id}/offers/{offer}/decline", first, offer)
                .then()
                .statusCode(200)
                .body("offer_id", equalTo(offer.toString()))
                .body("status", equalTo("DECLINED"));

        assertThat(counters(first)).containsExactly(0, 0);
        assertThat(offersOf(order)).containsExactly(first + ":DECLINED");
        drain();
        assertThat(offersOf(order)).containsExactly(first + ":DECLINED", second + ":PENDING");

        // the declined offer can not be accepted or declined again
        accept(first, offer).statusCode(409).body("code", equalTo("offer-unavailable"));
        given().header("Authorization", "Bearer " + token(first, Role.RIDER))
                .post("/api/riders/{id}/offers/{offer}/decline", first, offer)
                .then()
                .statusCode(409);
        assertThat(counters(first)).containsExactly(0, 0);
    }

    // --- cancel side effects (listener, same transaction) ------------------------------------

    @Test
    void cancellingAReadyOrderWithAnOpenOfferWithdrawsItAndFreesTheSlot() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);
        drain();
        UUID offer = offerOf(order);

        status(adminToken, order, "CANCELLED").statusCode(200).body("status", equalTo("CANCELLED"));

        assertThat(offersOf(order)).containsExactly(rider + ":WITHDRAWN");
        assertThat(counters(rider)).containsExactly(0, 0);
        assertThat(jobResult(order)).isEqualTo("DONE/CANCELLED");
        accept(rider, offer).statusCode(409).body("code", equalTo("offer-unavailable"));
        assertThat(counters(rider)).containsExactly(0, 0);
        assertStatsClean();
    }

    @Test
    void cancellingAfterTheAcceptEndsTheAssignmentAndReleasesTheLoad() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);
        drain();
        accept(rider, offerOf(order)).statusCode(200);
        assertThat(activeSet(rider)).containsExactly(order.toString());

        status(adminToken, order, "CANCELLED").statusCode(200);

        assertThat(assignmentStatus(order)).isEqualTo("CANCELLED");
        assertThat(counters(rider)).containsExactly(0, 0);
        assertThat(activeSet(rider)).isEmpty();
        assertStatsClean();
    }

    @Test
    void aRolledBackCancelLeavesTheCountersAlone() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);
        drain();
        accept(rider, offerOf(order)).statusCode(200);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
                    jdbc.sql("UPDATE orders SET status = 'CANCELLED' WHERE id = :id")
                            .param("id", order)
                            .update();
                    ctx.publishEvent(new com.tomatolive.order.OrderStatusChanged(
                            order,
                            com.tomatolive.order.OrderStatus.READY,
                            com.tomatolive.order.OrderStatus.CANCELLED,
                            null,
                            "ADMIN",
                            java.time.Instant.now()));
                    assertThat(counters(rider)).as("visible inside").containsExactly(0, 0);
                    throw new IllegalStateException("boom");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(counters(rider)).containsExactly(1, 0);
        assertThat(assignmentStatus(order)).isEqualTo("ACTIVE");
        assertThat(activeSet(rider)).as("Redis only changes after a commit").containsExactly(order.toString());
    }

    // --- pickup and delivery end to end -----------------------------------------------------

    @Test
    void theAssignedRiderPicksUpAndDeliversAndTheirLoadReturnsToZero() {
        UUID rider = riderAt(north(100), 2);
        UUID stranger = riderAt(north(200), 2);
        UUID order = readyOrder(CENTER);
        drain();
        accept(rider, offerOf(order)).statusCode(200);
        String riderToken = token(rider, Role.RIDER);

        status(token(stranger, Role.RIDER), order, "PICKED_UP").statusCode(403);
        status(riderToken, order, "PICKED_UP").statusCode(200).body("status", equalTo("PICKED_UP"));
        assertThat(counters(rider)).as("picked up is still active").containsExactly(1, 0);
        assertThat(activeSet(rider)).containsExactly(order.toString());

        status(riderToken, order, "DELIVERED").statusCode(200).body("status", equalTo("DELIVERED"));

        assertThat(counters(rider)).containsExactly(0, 0);
        assertThat(assignmentStatus(order)).isEqualTo("COMPLETED");
        assertThat(activeSet(rider)).isEmpty();
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/orders/{id}", order)
                .then()
                .statusCode(200)
                .body("rider_id", equalTo(rider.toString()))
                .body("status", equalTo("DELIVERED"));
        assertStatsClean();
        // the freed slot is usable again
        UUID next = readyOrder(CENTER);
        drain();
        assertThat(offersOf(next)).hasSize(1);
        given().header("Authorization", "Bearer " + adminToken)
                .get("/api/orders/{id}", next)
                .then()
                .body("rider_id", nullValue());
    }

    @Test
    void aFullRiderGetsNoOfferUntilADeliveryFreesASlot() {
        UUID rider = riderAt(north(100), 1);
        UUID first = readyOrder(CENTER);
        drain();
        accept(rider, offerOf(first)).statusCode(200);
        UUID second = readyOrder(CENTER);
        drain();
        assertThat(offersOf(second)).as("rider is full").isEmpty();

        String riderToken = token(rider, Role.RIDER);
        status(riderToken, first, "PICKED_UP").statusCode(200);
        status(riderToken, first, "DELIVERED").statusCode(200);
        jdbc.sql("UPDATE dispatch_job SET run_at = clock_timestamp()").update();
        drain();

        assertThat(offersOf(second)).containsExactly(rider + ":PENDING");
    }
}
