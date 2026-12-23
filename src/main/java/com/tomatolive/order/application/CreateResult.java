package com.tomatolive.order.application;

import java.util.UUID;

/** Outcome of an idempotent create: the stored JSON body to return, and whether it is a replay. */
public record CreateResult(UUID orderId, int status, String body, boolean replayed) {}
