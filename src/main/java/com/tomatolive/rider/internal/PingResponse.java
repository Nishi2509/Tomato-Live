package com.tomatolive.rider.internal;

import java.time.Instant;
import java.util.UUID;

record PingResponse(UUID riderId, boolean online, Instant ts) {}
