package com.tomatolive.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PoliciesTests {

    @ParameterizedTest
    @CsvSource({
        "POST,/api/auth/login,login,true",
        "POST,/api/auth/register,register,true",
        "POST,/api/support/ask,support,false",
        "POST,/api/riders/abc/location,ping,false",
        "POST,/api/orders,orders,false",
        "POST,/api/payments/webhook,webhook,true",
        "GET,/api/riders/abc/offers,default,false",
        "POST,/api/riders/abc/offers/o1/accept,default,false",
        "POST,/api/orders/abc/status,default,false",
        "GET,/api/orders/abc,default,false",
        "GET,/api/orders,default,false",
        "POST,/api/me/password,login,false"
    })
    void resolvesPolicy(String method, String path, String policy, boolean perIp) {
        assertThat(Policies.resolve(method, path)).contains(new Policies.Match(policy, perIp));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/eval/actors",
                "/api/eval/anything/else",
                "/docs",
                "/v3/api-docs",
                "/swagger-ui/index.html",
                "/actuator/health",
                "/actuator/health/liveness"
            })
    void exemptRoutes(String path) {
        assertThat(Policies.resolve("POST", path)).isEqualTo(Optional.empty());
        assertThat(Policies.resolve("GET", path)).isEqualTo(Optional.empty());
    }

    @Test
    void sseTrackIsExemptButOtherTrackMethodsAreNot() {
        assertThat(Policies.resolve("GET", "/api/orders/abc/track")).isEmpty();
        assertThat(Policies.resolve("POST", "/api/orders/abc/track")).isPresent();
    }
}
