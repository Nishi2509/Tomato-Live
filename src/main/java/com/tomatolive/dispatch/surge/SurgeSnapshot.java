package com.tomatolive.dispatch.surge;

import java.time.Instant;

/** The surge state of one cell as stored in Redis. */
public record SurgeSnapshot(String cell, SurgeLevel level, double ratio, double demand, int supply, Instant at) {}
