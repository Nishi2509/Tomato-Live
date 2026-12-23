package com.tomatolive.tracking.sse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.tomatolive.rider.RiderLocator;
import com.tomatolive.shared.security.Role;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** A stream whose snapshot cannot be built must not leave a client, a subscription or a gauge count behind. */
class TrackSnapshotFailureTests extends TrackTestBase {

    @MockitoSpyBean
    RiderLocator riders;

    @Test
    void aFailingSnapshotReleasesTheClient() throws Exception {
        UUID rider = riderAt(north(100));
        UUID order = insertOrder("PICKED_UP", rider);
        doThrow(new IllegalStateException("redis down")).when(riders).position(any());

        try (SseClient sse = follow(order, token(customer, Role.CUSTOMER))) {
            assertThat(sse.status).isEqualTo(500);
        }

        awaitNoConnections();
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .until(() -> subscribers(order) == 0);
    }
}
