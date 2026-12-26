package com.tomatolive.dispatch.worker;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;

import com.tomatolive.rider.RiderAccounts;
import com.tomatolive.rider.RiderCapacity;
import com.tomatolive.rider.RiderLocator;
import com.tomatolive.shared.approval.ApprovalStatus;
import com.tomatolive.shared.security.Role;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Only approved riders are ever offered an order (REQ-023). No worker threads: the tests drive the engine. */
@TestPropertySource(properties = {"app.dispatch.workers=0", "app.dispatch.candidate-limit=2"})
class RiderApprovalDispatchTests extends DispatchTestBase {

    @MockitoSpyBean
    RiderLocator locator;

    private void review(UUID rider, ApprovalStatus status) {
        assertThat(ctx.getBean(RiderAccounts.class).review(rider, status, null, Instant.now()))
                .isTrue();
    }

    @Test
    void pendingRiderIsSkippedForAFartherApprovedOneAndEligibleAfterApproval() {
        List<UUID> riders = ridersAt(1, north(100), north(900));
        UUID near = riders.get(0);
        UUID far = riders.get(1);
        review(near, ApprovalStatus.PENDING);

        UUID first = readyOrder(CENTER);
        drain();
        assertThat(pendingOfferRider(first)).isEqualTo(far);
        assertThat(counters(near)).containsExactly(0, 0);

        review(near, ApprovalStatus.APPROVED);
        UUID second = readyOrder(CENTER);
        drain();
        assertThat(pendingOfferRider(second)).isEqualTo(near);
    }

    @Test
    void unapprovedRidersFillingTheCandidateLimitDoNotHideAnApprovedOne() {
        List<UUID> riders = ridersAt(1, north(100), north(200), north(300), north(400), north(500), north(900));
        riders.subList(0, 5).forEach(r -> review(r, ApprovalStatus.PENDING));

        UUID order = readyOrder(CENTER);
        drain();

        assertThat(pendingOfferRider(order)).isEqualTo(riders.get(5));
    }

    @Test
    void nobodyApprovedMeansNoOfferAndTheGuardRefusesAReservation() {
        UUID rider = riderAt(north(100), 2);
        review(rider, ApprovalStatus.REJECTED);

        UUID order = readyOrder(CENTER);
        drain();

        assertThat(offersOf(order)).isEmpty();
        assertThat(jobResult(order)).isEqualTo("PENDING/NO_CANDIDATES");
        RiderCapacity capacity = ctx.getBean(RiderCapacity.class);
        assertThat(capacity.freeSlots(List.of(rider))).isEmpty();
        assertThat(tx.<Boolean>execute(s -> capacity.reserve(rider))).isFalse();
    }

    @Test
    void rejectingAnApprovedRiderStopsNewOffersAndLeavesTheOpenOneAlone() {
        UUID rider = riderAt(north(100), 2);
        UUID held = readyOrder(CENTER);
        drain();
        assertThat(pendingOfferRider(held)).isEqualTo(rider);

        review(rider, ApprovalStatus.REJECTED);
        UUID next = readyOrder(CENTER);
        drain();

        assertThat(offersOf(next)).isEmpty();
        assertThat(pendingOfferRider(held)).isEqualTo(rider);
        assertThat(counters(rider)).containsExactly(0, 1);
    }

    @Test
    void anOfferOpenAtRejectionCanStillBeAcceptedWithinItsWindow() {
        UUID rider = riderAt(north(100), 2);
        UUID order = readyOrder(CENTER);
        drain();
        UUID offer = jdbc.sql("SELECT id FROM offer WHERE order_id = :id AND status = 'PENDING'")
                .param("id", order)
                .query(UUID.class)
                .single();

        review(rider, ApprovalStatus.REJECTED);

        given().header("Authorization", "Bearer " + token(rider, Role.RIDER))
                .post("/api/riders/{id}/offers/{offer}/accept", rider, offer)
                .then()
                .statusCode(200);
        assertThat(counters(rider)).containsExactly(1, 0);
    }

    @Test
    void aFullFleetCostsOneExtraSearchNotOnePerRadiusStep() {
        List<UUID> riders = ridersAt(1, north(100), north(200), north(300), north(400), north(500), north(600));
        jdbc.sql("UPDATE rider SET active_load = capacity").update();
        UUID order = readyOrder(CENTER);
        clearInvocations(locator);

        assertThat(engine.runOnce()).isTrue();

        assertThat(offersOf(order)).isEmpty();
        assertThat(jobResult(order)).isEqualTo("PENDING/NO_CANDIDATES");
        // candidate-limit is 2: one saturated page, then one search 20 times as wide at the largest radius
        verify(locator).nearbyOnline(any(), anyDouble(), eq(2));
        verify(locator).nearbyOnline(any(), eq(6000.0), eq(40));
        assertThat(riders).hasSize(6);
    }
}
