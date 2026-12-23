package com.tomatolive.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.shared.config.PropertiesConfig;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The prod profile must not start with a missing or weak JWT secret. */
class ProdSecretStartupTests {

    @Configuration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class, JwtConfig.class, ClockConfig.class);

    @Test
    void prodWithBlankSecretFailsToStart() {
        runner.withPropertyValues("spring.profiles.active=prod", "app.jwt.secret=")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void prodWithShortSecretFailsToStart() {
        runner.withPropertyValues("spring.profiles.active=prod", "app.jwt.secret=too-short")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void prodWithStrongSecretStarts() {
        runner.withPropertyValues("spring.profiles.active=prod", "app.jwt.secret=" + "k".repeat(40))
                .run(ctx -> assertThat(ctx).hasNotFailed().hasSingleBean(TokenIssuer.class));
    }

    @Test
    void nonProdWithBlankSecretStartsWithEphemeralKey() {
        runner.withPropertyValues("app.jwt.secret=")
                .run(ctx -> assertThat(ctx).hasNotFailed().hasSingleBean(TokenIssuer.class));
    }
}
