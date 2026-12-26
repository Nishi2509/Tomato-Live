package com.tomatolive.identity.internal;

import com.tomatolive.rider.RiderLocator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Fills in {@code online} for the riders of an admin list, with one Redis read per page. Call it outside a database
 * transaction. If Redis can not be read the riders show as offline: the list is still worth having.
 */
@Component
class RiderPresence {

    private static final Logger log = LoggerFactory.getLogger(RiderPresence.class);

    private final RiderLocator locator;

    RiderPresence(RiderLocator locator) {
        this.locator = locator;
    }

    List<AdminUserItem> apply(List<AdminUserItem> items) {
        List<UUID> riders = items.stream()
                .filter(AdminUserItem.Rider.class::isInstance)
                .map(i -> ((AdminUserItem.Rider) i).id())
                .toList();
        if (riders.isEmpty()) {
            return items;
        }
        Set<UUID> online;
        try {
            online = locator.online(riders);
        } catch (RuntimeException e) {
            log.warn("rider presence unavailable, listing riders as offline: {}", e.toString());
            return items;
        }
        return items.stream()
                .map(i -> i instanceof AdminUserItem.Rider r && online.contains(r.id()) ? r.asOnline() : i)
                .toList();
    }
}
