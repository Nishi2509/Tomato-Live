package com.tomatolive.support;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class JacksonSnakeCaseTests {

    record Sample(String orderId) {}

    @Test
    void propertyNamingStrategyPropertyProducesSnakeCase() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .withPropertyValues("spring.jackson.property-naming-strategy=SNAKE_CASE")
                .run(ctx -> assertThat(ctx.getBean(JsonMapper.class).writeValueAsString(new Sample("x")))
                        .isEqualTo("{\"order_id\":\"x\"}"));
    }
}
