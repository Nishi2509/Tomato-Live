package com.tomatolive.shared.ratelimit;

import com.tomatolive.support.IntegrationTest;
import com.tomatolive.support.TestcontainersConfig;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** Shares one Spring context (and its containers) between the rate-limit integration tests. */
@Import({TestcontainersConfig.class, RateLimitIntegrationBase.TestClock.class})
abstract class RateLimitIntegrationBase extends IntegrationTest {

    /** Settable bucket time; 0 would mean the real Redis clock. Starts at an arbitrary fixed instant. */
    static final AtomicLong NOW = new AtomicLong(1_800_000_000_000L);

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClock {
        @Bean
        @org.springframework.context.annotation.Primary
        RateLimitTimeSource testRateLimitTimeSource() {
            return NOW::get;
        }
    }
}
