package com.tomatolive.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.shared.config.PropertiesConfig;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class AppPropertiesTests {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PropertiesConfig.class);

    @Test
    void defaultsMatchArchitectureValues() {
        runner.run(ctx -> {
            AppProperties p = ctx.getBean(AppProperties.class);
            assertThat(p.dispatch().workers()).isEqualTo(4);
            assertThat(p.dispatch().offerTimeoutSeconds()).isEqualTo(30);
            assertThat(p.dispatch().riderOfflineAfterSeconds()).isEqualTo(60);
            assertThat(p.webhook().toleranceSeconds()).isEqualTo(300);
            assertThat(p.eval().enabled()).isFalse();
            assertThat(p.jwt().ttl()).isEqualTo(Duration.ofHours(24));
            assertThat(p.llm().provider()).isEqualTo("none");
        });
    }

    @Test
    void bindsKebabCaseProperties() {
        runner.withPropertyValues(
                        "app.dispatch.offer-timeout-seconds=5",
                        "app.eval.enabled=true",
                        "app.webhook.duplicate-status=200",
                        "app.cors-allowed-origins=http://a.test,http://b.test")
                .run(ctx -> {
                    AppProperties p = ctx.getBean(AppProperties.class);
                    assertThat(p.dispatch().offerTimeoutSeconds()).isEqualTo(5);
                    assertThat(p.eval().enabled()).isTrue();
                    assertThat(p.webhook().duplicateStatus()).isEqualTo(200);
                    assertThat(p.corsAllowedOrigins()).containsExactly("http://a.test", "http://b.test");
                });
    }
}
