package com.tomatolive.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real HTTP through the real filter chain, JWT and Redis. */
class RateLimitHttpTests extends RateLimitIntegrationBase {

    @LocalServerPort
    int port;

    @Autowired
    TokenIssuer tokens;

    @Autowired
    MeterRegistry meters;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> call(String method, String path, String token) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.ofString("{}"))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String token() {
        return tokens.issue(UUID.randomUUID(), Role.CUSTOMER);
    }

    @Test
    void exceedingTheLimitGives429ProblemAndRecoversAfterRefill() throws Exception {
        String token = token();
        // support: burst 10, 10 per minute (one token per 6 s)
        for (int i = 0; i < 10; i++) {
            var ok = call("POST", "/api/support/ask", token);
            assertThat(ok.statusCode()).as("request %d", i).isNotEqualTo(429);
            assertThat(ok.headers().firstValue("X-RateLimit-Limit")).contains("10");
        }
        double before =
                meters.counter("ratelimit.rejections", "policy", "support").count();
        var limited = call("POST", "/api/support/ask", token);

        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
        assertThat(limited.headers().firstValue("Retry-After")).contains("6");
        assertThat(limited.headers().firstValue("X-RateLimit-Limit")).contains("10");
        assertThat(limited.headers().firstValue("X-RateLimit-Remaining")).contains("0");
        assertThat(limited.headers().firstValue("X-RateLimit-Reset")).isPresent();
        assertThat(limited.headers().firstValue("X-Trace-Id")).isPresent();
        JsonNode body = JsonMapper.builder().build().readTree(limited.body());
        assertThat(body.get("code").asString()).isEqualTo("rate-limited");
        assertThat(body.get("status").asInt()).isEqualTo(429);
        assertThat(body.get("trace_id").asString()).isNotBlank();
        assertThat(meters.counter("ratelimit.rejections", "policy", "support").count())
                .isEqualTo(before + 1);

        RateLimitIntegrationBase.NOW.addAndGet(6_000); // fast-forward one refill interval
        assertThat(call("POST", "/api/support/ask", token).statusCode()).isNotEqualTo(429);
        assertThat(call("POST", "/api/support/ask", token).statusCode()).isEqualTo(429);
    }

    @Test
    void bucketsAreIndependentPerPrincipal() throws Exception {
        String a = token();
        String b = token();
        for (int i = 0; i < 10; i++) {
            call("POST", "/api/support/ask", a);
        }
        assertThat(call("POST", "/api/support/ask", a).statusCode()).isEqualTo(429);
        assertThat(call("POST", "/api/support/ask", b).statusCode()).isNotEqualTo(429);
    }

    @Test
    void exemptRoutesAreNeverLimited() throws Exception {
        for (int i = 0; i < 260; i++) { // above the default burst of 200
            assertThat(call("POST", "/api/eval/actors", null).statusCode())
                    .as("eval %d", i)
                    .isNotEqualTo(429);
        }
        for (int i = 0; i < 260; i++) {
            assertThat(call("GET", "/actuator/health", null).statusCode()).isNotEqualTo(429);
        }
    }

    @Test
    void unauthenticatedRequestsAreRejectedBySecurityNotCounted() throws Exception {
        assertThat(call("POST", "/api/support/ask", null).statusCode()).isEqualTo(401);
    }
}
