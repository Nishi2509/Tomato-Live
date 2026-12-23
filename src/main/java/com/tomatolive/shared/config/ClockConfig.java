package com.tomatolive.shared.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    /** UTC clock for application logic. Race-critical comparisons use the database clock instead. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
