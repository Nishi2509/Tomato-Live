package com.tomatolive.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

class RateLimitConfigTests {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(RateLimitConfig.class)
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
            .withBean(Clock.class, Clock::systemUTC);

    @Test
    void enabledByDefault() {
        runner.run(ctx -> assertThat(ctx).hasSingleBean(FilterRegistrationBean.class));
    }

    @Test
    void disabledByFlag() {
        runner.withPropertyValues("app.rate-limit.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(FilterRegistrationBean.class));
    }

    @Test
    void policyOverridesKeepOtherDefaults() {
        runner.withPropertyValues(
                        "app.rate-limit.policies.support.requests=3",
                        "app.rate-limit.policies.support.per=PT1S",
                        "app.rate-limit.policies.support.burst=7")
                .run(ctx -> {
                    var props = ctx.getBean(RateLimitProperties.class);
                    assertThat(props.limit("support").burst()).isEqualTo(7);
                    assertThat(props.limit("ping").burst()).isEqualTo(30);
                });
    }
}
