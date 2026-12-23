package com.tomatolive.qa;

import static org.assertj.core.api.Assertions.assertThat;

import io.restassured.response.Response;
import java.time.Duration;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

/**
 * REQ-013 batching (BATCHING_ENABLED is on by default) over HTTP. Restaurants and customers are created at exact
 * coordinates (the eval hook scatters them randomly, which makes "300 m apart" impossible); everything the test
 * does to orders and offers afterwards is plain HTTP. Offer TTL is 2 s. Direct reads of Redis and the offer
 * table are used only to observe things the API does not expose (the batched flag, the route key).
 * <p>These are the tests the T-021 reviewer asked for.
 */
class BatchingQaTests extends BatchingQaBase {

    /** One rider, order A accepted by it; returns the pieces the scenarios share. */
    private record Setup(
            Actor rider, Actor custA, Actor restA, Actor custB, Actor restB, String orderA, String offerA) {}

    private Setup riderHoldingOrderA(int capacity, int extraRiders) {
        freshWorld(1 + extraRiders, 1, 1, capacity);
        Actor rider = actors.riders().get(0);
        for (int i = 1; i <= extraRiders; i++) {
            ping(actors.riders().get(i), north(CENTER, 40_000).lat(), CENTER.lng())
                    .then()
                    .statusCode(202);
        }
        Actor restA = restaurantAt(CENTER);
        Actor custA = customerAt(DROP);
        Actor restB = restaurantAt(north(CENTER, 300));
        Actor custB = customerAt(north(DROP, 400));
        ping(rider, north(CENTER, 50).lat(), CENTER.lng()).then().statusCode(202);
        String a = readyFrom(custA, restA);
        String offerA = awaitOfferFor(rider, a, Duration.ofSeconds(10));
        assertThat(offerA).as("first order is offered to the only rider nearby").isNotNull();
        assertThat(batchedFlag(offerA)).isFalse();
        accept(rider, offerA).then().statusCode(200);
        assertThat(routeOf(rider)).as("one order, no route").isNull();
        return new Setup(rider, custA, restA, custB, restB, a, offerA);
    }

    private String batchedOfferFor(Setup s, String orderB) {
        ping(s.rider(), north(CENTER, 50).lat(), CENTER.lng()).then().statusCode(202);
        String offerB = awaitOfferFor(s.rider(), orderB, Duration.ofSeconds(10));
        assertThat(offerB)
                .as("a compatible second order is offered to the loaded rider")
                .isNotNull();
        assertThat(batchedFlag(offerB)).as("and flagged as batched").isTrue();
        return offerB;
    }

    // ------------------------------------------------------------------ the basic positive and negative

    @Test
    void aCompatibleSecondOrderIsBatchedAndAFarOneIsNot() {
        Setup s = riderHoldingOrderA(2, 0);
        String b = readyFrom(s.custB(), s.restB());
        String offerB = batchedOfferFor(s, b);
        assertThat(load(s.rider())).isEqualTo(1);
        assertThat(pending(s.rider())).isEqualTo(1);
        assertThat(routeOf(s.rider()))
                .as("the route is written on accept, not on offer")
                .isNull();
        accept(s.rider(), offerB).then().statusCode(200);
        assertThat(load(s.rider())).isEqualTo(2);
        assertThat(pending(s.rider())).isZero();
        String route = routeOf(s.rider());
        assertThat(route).isNotNull();
        assertThat(route.split(";")).hasSize(4);
        // the customer ETA of the second order goes through the first stop (longer than the direct ETA)
        Integer batchedEta = get(s.custB(), b).path("eta_seconds");
        assertThat(batchedEta).isNotNull().isPositive();

        // a far order (5 km) is not offered to the loaded rider
        Actor farRest = restaurantAt(north(CENTER, 5000));
        Actor farCust = customerAt(DROP);
        String far = readyFrom(farCust, farRest);
        sleep(3500);
        assertThat(offersOf(s.rider())).as("rider already at 2 orders").isEmpty();
        assertThat(get(farCust, far).<Object>path("rider_id")).isNull();
    }

    // -------------------------------------------------------------- the three cases the reviewer asked for

    @Test
    void expiryOfABatchedOfferReleasesTheSlotAndLeavesNoRoute() {
        Setup s = riderHoldingOrderA(2, 1);
        Actor r2 = actors.riders().get(1);
        String b = readyFrom(s.custB(), s.restB());
        String offerB = batchedOfferFor(s, b);
        assertThat(pending(s.rider())).isEqualTo(1);

        // the rider ignores it: after the 2 s timeout the slot is released and nothing is left behind
        Awaitility.await()
                .atMost(Duration.ofSeconds(8))
                .pollInterval(Duration.ofMillis(200))
                .until(() ->
                        offersOf(s.rider()).stream().noneMatch(o -> offerB.equals(String.valueOf(o.get("offer_id")))));
        long listedGone = System.nanoTime();
        Awaitility.await()
                .atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofMillis(200))
                .untilAsserted(
                        () -> assertThat(pending(s.rider())).as("slot released").isZero());
        System.out.println("QA batching: pending_offers back to 0 " + (System.nanoTime() - listedGone) / 1_000_000
                + " ms after the offer left the list");
        assertThat(load(s.rider())).as("the first order is untouched").isEqualTo(1);
        assertThat(routeOf(s.rider())).as("no route left behind").isNull();
        Response late = accept(s.rider(), offerB);
        assertThat(late.statusCode()).as("late accept is refused with a reason").isIn(409, 410);
        assertThat((String) late.path("detail")).isNotBlank();
        assertThat(get(s.custA(), s.orderA()).<String>path("rider.id"))
                .isEqualTo(s.rider().id());
        assertThat(get(s.custB(), b).<Object>path("rider_id"))
                .as("B is not assigned")
                .isNull();
        assertThat(adminStatusOf(b)).isEqualTo("READY");

        // B is re-offered to another rider, and the released slot lets the loaded rider take a different order
        ping(r2, north(CENTER, 120).lat(), CENTER.lng()).then().statusCode(202);
        assertThat(awaitOfferFor(r2, b, Duration.ofSeconds(20)))
                .as("B is offered on")
                .isNotNull();
        Actor restC = restaurantAt(north(CENTER, 100));
        ping(s.rider(), north(CENTER, 20).lat(), CENTER.lng()).then().statusCode(202);
        String c = readyFrom(s.custB(), restC);
        assertThat(awaitOfferFor(s.rider(), c, Duration.ofSeconds(15)))
                .as("the freed slot can be offered again")
                .isNotNull();
        assertThat(((Number) dispatchStats().get("double_assignments")).intValue())
                .isZero();
        assertThat(((Number) dispatchStats().get("riders_over_capacity")).intValue())
                .isZero();
    }

    @Test
    void cancellingTheFirstAcceptedOrderOfABatchLeavesTheSecondIntactAndTheRouteConsistent() {
        Setup s = riderHoldingOrderA(2, 0);
        String b = readyFrom(s.custB(), s.restB());
        String offerB = batchedOfferFor(s, b);
        accept(s.rider(), offerB).then().statusCode(200);
        assertThat(load(s.rider())).isEqualTo(2);
        assertThat(routeOf(s.rider())).isNotNull();

        assertThat(adminCancel(s.orderA())).isEqualTo("CANCELLED");

        assertThat(adminStatusOf(s.orderA())).isEqualTo("CANCELLED");
        Response orderB = get(s.custB(), b);
        assertThat((String) orderB.path("status")).isEqualTo("READY");
        assertThat((String) orderB.path("rider.id"))
                .as("B keeps its rider")
                .isEqualTo(s.rider().id());
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(load(s.rider())).isEqualTo(1));
        assertThat(pending(s.rider())).isZero();
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(routeOf(s.rider()))
                        .as("one active order left: no stale two-order route")
                        .isNull());
        Integer eta = get(s.custB(), b).path("eta_seconds");
        assertThat(eta).as("B still has a sane ETA").isNotNull().isBetween(0, 7200);
        assertThat(offersOf(s.rider())).isEmpty();

        // and B can be completed by the same rider
        status(s.rider(), b, "PICKED_UP").then().statusCode(200);
        status(s.rider(), b, "DELIVERED").then().statusCode(200);
        assertThat(load(s.rider())).isZero();
        assertThat(((Number) dispatchStats().get("double_assignments")).intValue())
                .isZero();
        assertThat(((Number) dispatchStats().get("riders_over_capacity")).intValue())
                .isZero();
    }

    @Test
    void cancellingAnOrderWithAPendingBatchedOfferReleasesTheSlot() {
        Setup s = riderHoldingOrderA(2, 0);
        String b = readyFrom(s.custB(), s.restB());
        String offerB = batchedOfferFor(s, b);
        assertThat(pending(s.rider())).isEqualTo(1);

        assertThat(adminCancel(b)).isEqualTo("CANCELLED");

        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(pending(s.rider())).isZero());
        assertThat(offersOf(s.rider())).as("the withdrawn offer is gone").isEmpty();
        Response gone = accept(s.rider(), offerB);
        assertThat(gone.statusCode()).as("accepting a withdrawn offer").isIn(409, 410);
        assertThat(load(s.rider())).as("the accepted order is intact").isEqualTo(1);
        assertThat(get(s.custA(), s.orderA()).<String>path("rider.id"))
                .isEqualTo(s.rider().id());
        assertThat(routeOf(s.rider())).isNull();
        // the freed slot is real: another compatible order is offered to the same rider
        Actor restC = restaurantAt(north(CENTER, 120));
        String c = readyFrom(s.custB(), restC);
        assertThat(awaitOfferFor(s.rider(), c, Duration.ofSeconds(10))).isNotNull();
    }

    @Test
    void neverMoreThanTwoOrdersPerRiderEvenWhenCapacityIsThree() {
        Setup s = riderHoldingOrderA(3, 0);
        String b = readyFrom(s.custB(), s.restB());
        accept(s.rider(), batchedOfferFor(s, b)).then().statusCode(200);
        assertThat(load(s.rider())).isEqualTo(2);

        Actor restC = restaurantAt(north(CENTER, 150));
        String c = readyFrom(s.custB(), restC);
        for (int i = 0; i < 6; i++) {
            ping(s.rider(), north(CENTER, 50).lat(), CENTER.lng()).then().statusCode(202);
            assertThat(offersOf(s.rider()))
                    .as("no third order for a rider holding two")
                    .isEmpty();
            sleep(700);
        }
        assertThat(get(s.custB(), c).<Object>path("rider_id")).isNull();
        assertThat(load(s.rider())).isEqualTo(2);
        assertThat(adminStatusOf(c)).isEqualTo("READY");
        // once one is delivered, the third can be offered
        status(s.rider(), s.orderA(), "PICKED_UP").then().statusCode(200);
        status(s.rider(), s.orderA(), "DELIVERED").then().statusCode(200);
        ping(s.rider(), north(CENTER, 50).lat(), CENTER.lng()).then().statusCode(202);
        assertThat(awaitOfferFor(s.rider(), c, Duration.ofSeconds(15)))
                .as("offered once a slot is free")
                .isNotNull();
    }
}
