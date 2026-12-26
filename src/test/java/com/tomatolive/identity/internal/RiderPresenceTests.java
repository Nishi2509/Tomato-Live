package com.tomatolive.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomatolive.rider.RiderLocator;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RiderPresenceTests {

    private final RiderLocator locator = mock(RiderLocator.class);
    private final RiderPresence presence = new RiderPresence(locator);

    private static AdminUserItem.Rider rider() {
        return new AdminUserItem.Rider(
                UUID.randomUUID(), "R", "r@example.com", "RIDER", Instant.EPOCH, "APPROVED", null, null, 2, 0, false);
    }

    @Test
    void marksOnlyTheOnlineRiders() {
        AdminUserItem.Rider on = rider();
        AdminUserItem.Rider off = rider();
        when(locator.online(any())).thenReturn(Set.of(on.id()));

        assertThat(presence.apply(List.of(on, off))).containsExactly(on.asOnline(), off);
    }

    @Test
    void aRedisFailureListsEveryoneAsOfflineInsteadOfFailing() {
        AdminUserItem.Rider r = rider();
        when(locator.online(any())).thenThrow(new IllegalStateException("redis down"));

        assertThat(presence.apply(List.of(r))).containsExactly(r);
    }
}
