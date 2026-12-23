package com.tomatolive.shared;

import com.tomatolive.shared.config.PropertiesConfig;
import com.tomatolive.shared.security.SecurityConfig;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Clock;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/** Web slice with the real security chain, advice and the probe controller; no database. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ActiveProfiles(ProbeController.PROFILE)
@WebMvcTest(controllers = ProbeController.class)
@Import({ProbeController.class, SecurityConfig.class, PropertiesConfig.class, ApiSliceTest.Clocks.class})
@TestPropertySource(
        properties = {
            "app.jwt.secret=test-secret-test-secret-test-secret-0123456789",
            "app.cors-allowed-origins=http://localhost:3000",
            "spring.jackson.property-naming-strategy=SNAKE_CASE"
        })
public @interface ApiSliceTest {

    @TestConfiguration
    class Clocks {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }
}
