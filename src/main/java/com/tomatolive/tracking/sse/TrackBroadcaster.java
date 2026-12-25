package com.tomatolive.tracking.sse;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes a tracking event to {@code track:order:{id}}; every instance with a client for the order
 * (including this one) picks it up from there. The SSE id is the order's sequence, {@code INCR
 * order:{id}:seq}. A Redis failure is logged and swallowed: tracking must never break the request that
 * caused the event (a status change, a ping).
 */
@Component
class TrackBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(TrackBroadcaster.class);
    private static final Duration SEQ_TTL = Duration.ofHours(6);

    private static final DefaultRedisScript<Long> NUMSUB =
            new DefaultRedisScript<>("return redis.call('PUBSUB', 'NUMSUB', ARGV[1])[2]", Long.class);

    /** KEYS[1] sequence key; ARGV: channel, event (JSON string), data (JSON), sequence ttl seconds. */
    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>("""
            local seq = redis.call('INCR', KEYS[1])
            if seq == 1 then redis.call('EXPIRE', KEYS[1], tonumber(ARGV[4])) end
            redis.call('PUBLISH', ARGV[1],
              '{"id":' .. seq .. ',"event":' .. ARGV[2] .. ',"data":' .. ARGV[3] .. '}')
            return seq
            """, Long.class);

    private final StringRedisTemplate redis;
    private final JsonMapper mapper;

    TrackBroadcaster(StringRedisTemplate redis, JsonMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    static String channel(UUID orderId) {
        return TrackHub.CHANNEL_PREFIX + orderId;
    }

    /**
     * Whether any instance has a client for the order (PUBSUB NUMSUB). On a Redis error it answers true: the
     * only cost of a wrong yes is the work we would have done anyway.
     */
    boolean hasSubscribers(UUID orderId) {
        try {
            Long n = redis.execute(NUMSUB, List.of(), channel(orderId));
            return n == null || n > 0;
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** Serialises {@code data} with the application mapper (snake_case) and publishes it. */
    void publish(UUID orderId, String event, Object data) {
        try {
            // INCR and PUBLISH in one script: Redis runs it atomically, so two publishers of one order can
            // never publish id 9 before id 8 (BUG-011). The envelope is built here around the pre-serialised data.
            redis.execute(
                    PUBLISH,
                    List.of("order:" + orderId + ":seq"),
                    channel(orderId),
                    mapper.writeValueAsString(event),
                    mapper.writeValueAsString(data),
                    Long.toString(SEQ_TTL.toSeconds()));
        } catch (RuntimeException e) {
            log.warn("could not publish the {} event of order {}", event, orderId, e);
        }
    }
}
