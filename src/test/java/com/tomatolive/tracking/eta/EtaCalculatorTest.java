package com.tomatolive.tracking.eta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class EtaCalculatorTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    /** Metres per degree of latitude for the Haversine earth radius; meridian distances are then exact. */
    private static final double M_PER_DEG = 6_371_008.8 * Math.PI / 180;

    private final EtaCalculator calc = new EtaCalculator(20); // 20 km/h = 5.5556 m/s; x1.3 road factor

    /** A point this many metres north of the origin. */
    private static EtaPoint north(double metres) {
        return new EtaPoint(metres / M_PER_DEG, 0);
    }

    private static EtaInput input(
            EtaStatus status,
            int prepMin,
            Instant prepEnd,
            EtaPoint rider,
            Instant ping,
            List<EtaPoint> route,
            int surge) {
        return new EtaInput(status, NOW, prepMin, prepEnd, north(0), north(3000), rider, ping, route, surge);
    }

    @Test
    void placed_isPrepPlusSurgePlusTravel() {
        // 10 min prep + 120 s surge + 3 km*1.3 = 3900 m / 5.5556 = 702 s
        EtaResult r = calc.calculate(input(EtaStatus.PLACED, 10, null, null, null, null, 120));
        assertThat(r.etaSeconds()).isEqualTo(600 + 120 + 702);
        assertThat(r.etaAt()).isEqualTo(NOW.plusSeconds(1422));
        assertThat(r.basis().legsM()).containsExactly(3900L);
        assertThat(r.basis().surgeBufferS()).isEqualTo(120);
        assertThat(r.basis().stale()).isFalse();
    }

    @Test
    void accepted_usesRemainingPrep() {
        EtaResult r = calc.calculate(input(EtaStatus.ACCEPTED, 0, NOW.plusSeconds(300), null, null, null, 0));
        assertThat(r.etaSeconds()).isEqualTo(300 + 702);
    }

    @Test
    void accepted_prepAlreadyOverClampsRemainingPrepToZero() {
        EtaResult r = calc.calculate(input(EtaStatus.ACCEPTED, 0, NOW.minusSeconds(600), null, null, null, 0));
        assertThat(r.etaSeconds()).isEqualTo(702);
    }

    @Test
    void readyUnassigned_usesApproachEstimateAndSurge() {
        EtaResult r = calc.calculate(input(EtaStatus.READY, 0, null, null, null, null, 240));
        assertThat(r.etaSeconds()).isEqualTo(240 + 120 + 702);
    }

    @Test
    void readyAssigned_ridersLegToPickupPlusHandoverPlusDelivery() {
        // rider 1 km south of pickup: 1300 m = 234 s; +60 s pickup handover; +702 s
        EtaResult r = calc.calculate(input(EtaStatus.READY, 0, null, north(-1000), NOW.minusSeconds(5), null, 0));
        assertThat(r.basis().legsM()).containsExactly(1300L, 3900L);
        assertThat(r.etaSeconds()).isEqualTo(234 + 60 + 702);
        assertThat(r.basis().stale()).isFalse();
    }

    @Test
    void pickedUp_isRiderToDropOnly() {
        // rider at 1 km, drop at 3 km: 2000*1.3 = 2600 m / 5.5556 = 468 s
        EtaResult r = calc.calculate(input(EtaStatus.PICKED_UP, 0, null, north(1000), NOW.minusSeconds(5), null, 0));
        assertThat(r.etaSeconds()).isEqualTo(468);
    }

    @Test
    void multiStopRoute_secondDropIncludesFirstStopLegsAndHandover() {
        // rider at origin, first drop A at 1 km, this order's drop B at 3 km
        List<EtaPoint> route = List.of(north(1000), north(3000));
        EtaResult r = calc.calculate(input(EtaStatus.PICKED_UP, 0, null, north(0), NOW.minusSeconds(5), route, 0));
        assertThat(r.basis().legsM()).containsExactly(1300L, 2600L);
        // 3900 m = 702 s of travel + 60 s handover at A
        assertThat(r.etaSeconds()).isEqualTo(702 + 60);
    }

    @Test
    void delivered_isZero() {
        EtaResult r = calc.calculate(input(EtaStatus.DELIVERED, 0, null, null, null, null, 0));
        assertThat(r.etaSeconds()).isZero();
        assertThat(r.etaAt()).isEqualTo(NOW);
    }

    @Test
    void cancelled_hasNoEta() {
        EtaResult r = calc.calculate(input(EtaStatus.CANCELLED, 0, null, null, null, null, 0));
        assertThat(r.etaSeconds()).isNull();
        assertThat(r.etaAt()).isNull();
    }

    @Test
    void riderPingOlderThan30s_isFlaggedStale() {
        EtaResult fresh =
                calc.calculate(input(EtaStatus.PICKED_UP, 0, null, north(1000), NOW.minusSeconds(30), null, 0));
        EtaResult stale =
                calc.calculate(input(EtaStatus.PICKED_UP, 0, null, north(1000), NOW.minusSeconds(31), null, 0));
        assertThat(fresh.basis().stale()).isFalse();
        assertThat(stale.basis().stale()).isTrue();
    }

    @Test
    void pickedUpWithoutRider_isRejected() {
        assertThatThrownBy(() -> calc.calculate(input(EtaStatus.PICKED_UP, 0, null, null, null, null, 0)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void etaIsNeverNegative() {
        // rider exactly at the drop, no prep left: zero, not negative
        EtaInput in = new EtaInput(EtaStatus.PICKED_UP, NOW, 0, null, north(0), north(3000), north(3000), NOW, null, 0);
        assertThat(calc.calculate(in).etaSeconds()).isZero();
    }

    @Test
    void speedMustBePositive() {
        assertThatThrownBy(() -> new EtaCalculator(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
