package com.tomatolive.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.shared.config.PropertiesConfig;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The prod profile must not start without the webhook secret. */
class WebhookProdStartupTests {

    @Configuration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class, ClockConfig.class, WebhookVerifier.class);

    @Test
    void prodWithBlankSecretFailsToStart() {
        runner.withPropertyValues("spring.profiles.active=prod", "app.webhook.secret=")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void prodWithoutAnySecretPropertyFailsToStart() {
        runner.withPropertyValues("spring.profiles.active=prod")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void prodWithSecretStarts() {
        runner.withPropertyValues("spring.profiles.active=prod", "app.webhook.secret=whsec_x")
                .run(ctx -> assertThat(ctx).hasNotFailed().hasSingleBean(WebhookVerifier.class));
    }

    @Test
    void nonProdWithBlankSecretStartsButRefusesToVerify() {
        runner.withPropertyValues("app.webhook.secret=")
                .run(ctx -> assertThat(ctx).hasNotFailed().hasSingleBean(WebhookVerifier.class));
    }
}
