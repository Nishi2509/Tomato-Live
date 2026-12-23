package com.tomatolive.shared.ratelimit;

import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/** Runs the atomic token-bucket Lua script ({@code redis/ratelimit.lua}). */
public class RedisTokenBucket {

    /** Outcome of one take. Times are in millis. */
    public record Decision(boolean allowed, long remaining, long retryAfterMs, long resetMs) {}

    @SuppressWarnings({"rawtypes", "unchecked"})
    private final DefaultRedisScript<List> script;

    private final StringRedisTemplate redis;

    @SuppressWarnings({"rawtypes", "unchecked"})
    public RedisTokenBucket(StringRedisTemplate redis) {
        this.redis = redis;
        this.script = new DefaultRedisScript<>();
        this.script.setLocation(new ClassPathResource("redis/ratelimit.lua"));
        this.script.setResultType(List.class);
    }

    /**
     * Takes one token. {@code nowMillis} of 0 uses the Redis clock.
     *
     * @throws RuntimeException when Redis is unreachable; the caller decides to fail open
     */
    @SuppressWarnings("unchecked")
    public Decision tryAcquire(String key, double ratePerSecond, int burst, long nowMillis) {
        List<Long> r = redis.execute(
                script,
                List.of(key),
                Double.toString(ratePerSecond),
                Integer.toString(burst),
                Long.toString(nowMillis));
        if (r == null || r.size() < 4) {
            throw new IllegalStateException("unexpected rate limit script result");
        }
        return new Decision(r.get(0) == 1L, r.get(1), r.get(2), r.get(3));
    }
}
