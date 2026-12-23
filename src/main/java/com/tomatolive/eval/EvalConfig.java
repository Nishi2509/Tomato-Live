package com.tomatolive.eval;

import java.util.random.RandomGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.eval", name = "enabled", havingValue = "true")
class EvalConfig {

    /** A bean so tests can substitute a seeded generator. */
    @Bean
    RandomGenerator evalRandom() {
        return new java.security.SecureRandom();
    }
}
