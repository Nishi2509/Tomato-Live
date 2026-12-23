package com.tomatolive.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** No Docker: Redis is a mock that is down. */
class RateLimitFilterTests {

    @Test
    @SuppressWarnings("unchecked")
    void failsOpenWhenRedisIsDown() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("down"));
        var filter = new RateLimitFilter(
                new RedisTokenBucket(redis),
                new RateLimitProperties(true, null),
                () -> 0L,
                new SimpleMeterRegistry(),
                JsonMapper.builder().build(),
                Clock.fixed(Instant.parse("2026-12-22T00:00:00Z"), ZoneOffset.UTC));

        for (int i = 0; i < 3; i++) {
            var request = new MockHttpServletRequest("POST", "/api/support/ask");
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertThat(chain.getRequest()).as("request reached the application").isNotNull();
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    @Test
    void clientIpUsesTheProxyAppendedEntry() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.1");
        assertThat(RateLimitFilter.clientIp(request)).isEqualTo("10.0.0.1");
        request.addHeader("X-Forwarded-For", "6.6.6.6, 203.0.113.9");
        assertThat(RateLimitFilter.clientIp(request)).isEqualTo("203.0.113.9");
    }
}
