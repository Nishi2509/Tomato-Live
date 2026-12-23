package com.tomatolive.rider.internal;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.rider.RiderProvisioning;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.support.IntegrationTest;
import io.restassured.RestAssured;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * Shared context for the rider tests: a primary clock that runs in real time plus an adjustable
 * offset (so the 60 s offline rule is testable without sleeping), and the schedulers parked so
 * tests call the sweeper and the sampler flush explicitly.
 */
@TestPropertySource(properties = {"tomato.rider.sweep-interval=PT24H", "tomato.rider.sample-flush-interval=PT24H"})
@Import(RiderIntegrationBase.OffsetClockConfig.class)
public abstract class RiderIntegrationBase extends IntegrationTest {

    public static class OffsetClock extends Clock {
        private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);

        public void advance(Duration d) {
            offset.updateAndGet(o -> o.plus(d));
        }

        public void reset() {
            offset.set(Duration.ZERO);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(offset.get());
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OffsetClockConfig {
        @Bean
        @Primary
        OffsetClock offsetClock() {
            return new OffsetClock();
        }
    }

    protected static final GeoPoint CENTER = new GeoPoint(12.9716, 77.5946);

    @LocalServerPort
    protected int port;

    @Autowired
    protected OffsetClock clock;

    @Autowired
    protected StringRedisTemplate redis;

    // looked up, not injected: Modulith rejects field injection of another module's bean
    @Autowired
    private ApplicationContext context;

    @Autowired
    protected RiderProvisioning riderProvisioning;

    @BeforeEach
    void resetState() {
        RestAssured.port = port;
        RestAssured.baseURI = "http://localhost";
        clock.reset();
        redis.execute((org.springframework.data.redis.core.RedisCallback<Void>) c -> {
            c.serverCommands().flushAll();
            return null;
        });
    }

    protected List<UUID> newRiders(int n, int capacity) {
        List<UUID> ids = context.getBean(ActorProvisioning.class).createRiderUsers(n);
        riderProvisioning.createRiders(ids, capacity);
        return ids;
    }

    protected TokenIssuer tokens() {
        return context.getBean(TokenIssuer.class);
    }

    protected String token(UUID riderId) {
        return tokens().issue(riderId, Role.RIDER);
    }
}
