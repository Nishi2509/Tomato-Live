package com.tomatolive.shared.ratelimit;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.rate-limit.*}. Policies not overridden keep the ADR-0016 defaults, so a deployment
 * only sets what it wants to change, e.g. {@code app.rate-limit.policies.support.burst=20}.
 */
@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(@DefaultValue("true") boolean enabled, Map<String, Limit> policies) {

    /** {@code requests} tokens refilled every {@code per}; {@code burst} is the bucket capacity. */
    public record Limit(int requests, Duration per, int burst) {
        public Limit {
            if (requests <= 0 || burst <= 0 || per == null || per.isZero() || per.isNegative()) {
                throw new IllegalArgumentException("rate limit needs positive requests, per and burst");
            }
        }

        public double perSecond() {
            return requests * 1000.0 / per.toMillis();
        }
    }

    public Limit limit(String policy) {
        Limit override = policies == null ? null : policies.get(policy);
        return override != null ? override : Policies.DEFAULT_LIMITS.get(policy);
    }
}
