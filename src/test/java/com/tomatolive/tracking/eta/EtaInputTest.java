package com.tomatolive.tracking.eta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class EtaInputTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final EtaPoint A = new EtaPoint(12.97, 77.59);
    private static final EtaPoint B = new EtaPoint(12.99, 77.61);

    private static EtaInput input(EtaStatus status, Instant prepEnd, EtaPoint pickup, EtaPoint drop) {
        return new EtaInput(status, NOW, 15, prepEnd, pickup, drop, null, null, null, 0);
    }

    @Test
    void placedAndReadyNeedPickupAndDrop() {
        for (EtaStatus s : new EtaStatus[] {EtaStatus.PLACED, EtaStatus.READY}) {
            assertThatThrownBy(() -> input(s, null, null, B))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("pickup");
            assertThatThrownBy(() -> input(s, null, A, null))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("drop");
            assertThatCode(() -> input(s, null, A, B)).doesNotThrowAnyException();
        }
    }

    @Test
    void acceptedAlsoNeedsPrepEnd() {
        assertThatThrownBy(() -> input(EtaStatus.ACCEPTED, null, A, B))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("prepEnd");
        assertThat(input(EtaStatus.ACCEPTED, NOW, A, B).status()).isEqualTo(EtaStatus.ACCEPTED);
    }

    @Test
    void pickedUpNeedsOnlyTheDrop() {
        assertThatThrownBy(() -> input(EtaStatus.PICKED_UP, null, A, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("drop");
        assertThatCode(() -> input(EtaStatus.PICKED_UP, null, null, B)).doesNotThrowAnyException();
    }

    @Test
    void terminalStatusesNeedNoGeometry() {
        assertThatCode(() -> input(EtaStatus.DELIVERED, null, null, null)).doesNotThrowAnyException();
        assertThatCode(() -> input(EtaStatus.CANCELLED, null, null, null)).doesNotThrowAnyException();
    }
}
