package com.tomatolive.dispatch.batching;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.dispatch.application.AcceptService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/** BATCHING_ENABLED=false: loaded riders are eligible on capacity alone, no batch flag, no route. */
@TestPropertySource(
        properties = {
            "app.dispatch.workers=0",
            "app.dispatch.batching-enabled=false",
            "app.rate-limit.enabled=false",
            "app.surge.interval-ms=3600000"
        })
class BatchingDisabledTests extends BatchingTestBase {

    @Autowired
    AcceptService accept;

    @Test
    void aFarAwayOrderGoesToTheLoadedRiderUnflaggedAndNoRouteIsKept() {
        UUID rider = ridersAt(2, north(CENTER, 50)).get(0);
        UUID a = readyOrder(CENTER, DROP);
        drain();
        accept.accept(rider, offerOf(a));

        UUID far = readyOrder(north(CENTER, 5000), DROP);
        drain();

        UUID offer = offerOf(far);
        assertThat(offer).isNotNull();
        assertThat(offerRider(offer)).isEqualTo(rider);
        assertThat(batchedFlag(offer)).isFalse();
        accept.accept(rider, offer);
        assertThat(route(rider)).isNull();
    }
}
