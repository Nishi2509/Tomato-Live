package com.tomatolive.tracking.eta;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class EtaSmootherTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    private static EtaResult eta(EtaStatus status, int seconds, boolean stale) {
        return new EtaResult(seconds, NOW.plusSeconds(seconds), new EtaResult.Basis(status, List.of(), stale, 0));
    }

    @Test
    void firstValueIsRaw() {
        EtaResult raw = eta(EtaStatus.PICKED_UP, 600, false);
        assertThat(EtaSmoother.smooth(raw, null)).isEqualTo(raw);
    }

    @Test
    void sameStatus_blends40Raw60Previous() {
        // round(0.4*500 + 0.6*600) = 560
        EtaResult out = EtaSmoother.smooth(eta(EtaStatus.PICKED_UP, 500, false), eta(EtaStatus.PICKED_UP, 600, false));
        assertThat(out.etaSeconds()).isEqualTo(560);
        assertThat(out.etaAt()).isEqualTo(NOW.plusSeconds(560));
    }

    @Test
    void converges_toConstantRaw() {
        EtaResult prev = eta(EtaStatus.PICKED_UP, 1000, false);
        EtaResult raw = eta(EtaStatus.PICKED_UP, 400, false);
        for (int i = 0; i < 20; i++) {
            prev = EtaSmoother.smooth(raw, prev);
        }
        assertThat(prev.etaSeconds()).isBetween(399, 401);
    }

    @Test
    void statusChange_resetsToRaw() {
        EtaResult raw = eta(EtaStatus.PICKED_UP, 300, false);
        assertThat(EtaSmoother.smooth(raw, eta(EtaStatus.READY, 900, false))).isEqualTo(raw);
    }

    @Test
    void statusChange_resetsToRawEvenWhenTheRiderIsStale() {
        // the previous figure belongs to the READY stage; a stale PICKED_UP reading must not inherit it
        EtaResult raw = eta(EtaStatus.PICKED_UP, 300, true);
        EtaResult out = EtaSmoother.smooth(raw, eta(EtaStatus.READY, 900, false));
        assertThat(out).isEqualTo(raw);
        assertThat(out.etaSeconds()).isEqualTo(300);
    }

    @Test
    void staleRider_keepsPreviousAndFlagsStale() {
        EtaResult prev = eta(EtaStatus.PICKED_UP, 600, false);
        EtaResult out = EtaSmoother.smooth(eta(EtaStatus.PICKED_UP, 100, true), prev);
        assertThat(out.etaSeconds()).isEqualTo(600);
        assertThat(out.etaAt()).isEqualTo(prev.etaAt());
        assertThat(out.basis().stale()).isTrue();
    }

    @Test
    void cancelled_passesThroughAndDeliveredResetsToZero() {
        EtaResult cancelled = new EtaResult(null, null, new EtaResult.Basis(EtaStatus.CANCELLED, List.of(), false, 0));
        assertThat(EtaSmoother.smooth(cancelled, eta(EtaStatus.READY, 900, false)))
                .isEqualTo(cancelled);
        assertThat(EtaSmoother.smooth(eta(EtaStatus.DELIVERED, 0, false), eta(EtaStatus.PICKED_UP, 90, false))
                        .etaSeconds())
                .isZero();
    }
}
