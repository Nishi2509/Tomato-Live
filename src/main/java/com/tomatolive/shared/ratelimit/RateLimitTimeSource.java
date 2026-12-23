package com.tomatolive.shared.ratelimit;

/**
 * Where bucket time comes from. Production returns 0, meaning "use the Redis server clock", which
 * keeps several app instances consistent. Tests supply a settable clock to fast-forward refills.
 */
@FunctionalInterface
public interface RateLimitTimeSource {

    /** Epoch millis, or 0 to let Redis decide. */
    long nowMillis();
}
