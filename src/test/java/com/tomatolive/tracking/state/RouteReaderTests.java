package com.tomatolive.tracking.state;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.tracking.eta.EtaPoint;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RouteReaderTests {

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final String route =
            "P," + a + ",12.1,77.1;P," + b + ",12.2,77.2;D," + b + ",12.3,77.3;D," + a + ",12.4,77.4";

    @Test
    void secondOrderRouteRunsThroughTheFirstOrdersPickupAndItsOwnDrop() {
        assertThat(RouteReader.parse(route, b, false))
                .containsExactly(new EtaPoint(12.1, 77.1), new EtaPoint(12.2, 77.2), new EtaPoint(12.3, 77.3));
    }

    @Test
    void lastDropIncludesEveryStop() {
        assertThat(RouteReader.parse(route, a, false)).hasSize(4);
    }

    @Test
    void anOrderAlreadyPickedUpSkipsItsOwnPickup() {
        assertThat(RouteReader.parse(route, b, true))
                .containsExactly(new EtaPoint(12.1, 77.1), new EtaPoint(12.3, 77.3));
    }

    @Test
    void aRouteWithoutThisOrderIsStale() {
        assertThat(RouteReader.parse(route, UUID.randomUUID(), false)).isEmpty();
    }

    @Test
    void anOrderNotYetPickedUpWhoseRouteLacksItsPickupIsStale() {
        String withoutPickup = "P," + a + ",12.1,77.1;D," + b + ",12.3,77.3;D," + a + ",12.4,77.4";
        assertThat(RouteReader.parse(withoutPickup, b, false)).isEmpty();
    }

    @Test
    void garbageIsStale() {
        assertThat(RouteReader.parse("nonsense", a, false)).isEqualTo(List.of());
    }
}
