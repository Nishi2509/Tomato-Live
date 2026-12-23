package com.tomatolive.shared.ratelimit;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Wires the limiter. {@code RATE_LIMIT_ENABLED=false} (app.rate-limit.enabled) removes the filter entirely. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
@ConditionalOnProperty(prefix = "app.rate-limit", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RateLimitConfig {

    @Bean
    @ConditionalOnMissingBean
    RateLimitTimeSource rateLimitTimeSource() {
        return () -> 0L;
    }

    @Bean
    RedisTokenBucket redisTokenBucket(StringRedisTemplate redis) {
        return new RedisTokenBucket(redis);
    }

    @Bean
    FilterRegistrationBean<RateLimitFilter> rateLimitFilter(
            RedisTokenBucket bucket,
            RateLimitProperties props,
            RateLimitTimeSource timeSource,
            MeterRegistry meters,
            JsonMapper mapper,
            Clock clock) {
        var registration =
                new FilterRegistrationBean<>(new RateLimitFilter(bucket, props, timeSource, meters, mapper, clock));
        registration.setOrder(RateLimitFilter.ORDER);
        registration.addUrlPatterns("/api/*");
        return registration;
    }
}
