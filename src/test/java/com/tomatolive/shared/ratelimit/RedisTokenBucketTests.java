package com.tomatolive.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.shared.ratelimit.RateLimitProperties.Limit;
import com.tomatolive.shared.ratelimit.RedisTokenBucket.Decision;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisTokenBucketTests extends RateLimitIntegrationBase {

    @Autowired
    StringRedisTemplate redis;

    private RedisTokenBucket bucket() {
        return new RedisTokenBucket(redis);
    }

    @Test
    void fiftyParallelRequestsOnABucketOfTenAdmitExactlyTen() throws Exception {
        String key = "rl:test:" + UUID.randomUUID();
        RedisTokenBucket bucket = bucket();
        long frozen = 1_800_000_000_000L; // no refill while the race runs
        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Callable<Boolean> task = () -> {
                start.await();
                return bucket.tryAcquire(key, 1.0, 10, frozen).allowed();
            };
            results.add(pool.submit(task));
        }
        start.countDown();
        int allowed = 0;
        for (Future<Boolean> f : results) {
            if (f.get()) {
                allowed++;
            }
        }
        pool.shutdown();
        assertThat(allowed).isEqualTo(10);
    }

    @Test
    void refillsByElapsedTimeAndReportsRetryAfter() {
        String key = "rl:test:" + UUID.randomUUID();
        RedisTokenBucket bucket = bucket();
        long t = 1_000_000L;
        for (int i = 0; i < 2; i++) {
            assertThat(bucket.tryAcquire(key, 1.0, 2, t).allowed()).isTrue();
        }
        Decision denied = bucket.tryAcquire(key, 1.0, 2, t);
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.retryAfterMs()).isEqualTo(1000);
        assertThat(bucket.tryAcquire(key, 1.0, 2, t + 999).allowed()).isFalse();
        assertThat(bucket.tryAcquire(key, 1.0, 2, t + 1000).allowed()).isTrue();
        // refill never exceeds the burst
        assertThat(bucket.tryAcquire(key, 1.0, 2, t + 60_000).remaining()).isEqualTo(1);
    }

    @Test
    void usesTheRedisClockWhenNoTimeIsPassedAndBucketsExpire() {
        String key = "rl:test:" + UUID.randomUUID();
        Decision d = bucket().tryAcquire(key, 10.0, 5, 0);
        assertThat(d.allowed()).isTrue();
        Long ttl = redis.getExpire(key, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertThat(ttl).isPositive().isLessThanOrEqualTo(1000L); // 2 x (5 / 10 s), floored at 1 s
    }

    /**
     * One actor per bucket, over 30 simulated seconds, at the evaluator's rates with the production
     * default limits: nothing may be rejected.
     */
    @Test
    void evaluatorLoadNeverTripsTheDefaultLimits() {
        RedisTokenBucket bucket = bucket();
        String run = UUID.randomUUID().toString();
        Limit ping = Policies.DEFAULT_LIMITS.get("ping");
        Limit dflt = Policies.DEFAULT_LIMITS.get("default");
        Limit orders = Policies.DEFAULT_LIMITS.get("orders");
        long t0 = 2_000_000L;
        int rejected = 0;

        for (int sec = 0; sec < 30; sec++) {
            long now = t0 + sec * 1000L;
            for (int rider = 0; rider < 100; rider++) {
                if (sec % 5 == 0) {
                    rejected += reject(bucket, "rl:ping:" + run + rider, ping, now);
                }
                rejected += reject(bucket, "rl:default:" + run + rider, dflt, now); // poll offers
                rejected += reject(bucket, "rl:default:" + run + rider, dflt, now); // accept 1
                rejected += reject(bucket, "rl:default:" + run + rider, dflt, now); // accept 2
            }
            for (int restaurant = 0; restaurant < 20; restaurant++) {
                rejected += reject(bucket, "rl:default:" + run + "r" + restaurant, dflt, now); // status update
            }
        }
        // One customer fires all 300 orders in the same instant (worst case from ADR-0016).
        for (int i = 0; i < 300; i++) {
            rejected += reject(bucket, "rl:orders:" + run + "c", orders, t0);
        }
        assertThat(rejected).isZero();
    }

    private static int reject(RedisTokenBucket bucket, String key, Limit limit, long now) {
        return bucket.tryAcquire(key, limit.perSecond(), limit.burst(), now).allowed() ? 0 : 1;
    }

    @Test
    void limitConvertsToPerSecond() {
        assertThat(new Limit(10, Duration.ofMinutes(1), 10).perSecond())
                .isCloseTo(1 / 6.0, org.assertj.core.data.Offset.offset(1e-9));
    }
}
