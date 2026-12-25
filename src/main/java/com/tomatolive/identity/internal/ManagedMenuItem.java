package com.tomatolive.identity.internal;

import java.math.BigDecimal;
import java.util.UUID;

/** A menu item as its owner sees it, including the hidden flag. */
record ManagedMenuItem(UUID id, String name, BigDecimal price, boolean available) {

    static ManagedMenuItem of(MenuItem item) {
        return new ManagedMenuItem(item.getId(), item.getName(), item.getPrice(), item.isAvailable());
    }
}
