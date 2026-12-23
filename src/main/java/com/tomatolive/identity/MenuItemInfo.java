package com.tomatolive.identity;

import java.math.BigDecimal;
import java.util.UUID;

/** A menu entry; the price here is the source of truth for server-side order pricing. */
public record MenuItemInfo(UUID id, String name, BigDecimal price) {}
