package com.tomatolive.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Sign-up is limited per client IP (burst 5, 5 per minute), with the shared fixed rate-limit clock. */
class RegisterRateLimitTests extends RateLimitIntegrationBase {

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> register() throws Exception {
        String body =
                "{\"email\":\"rl-" + UUID.randomUUID() + "@example.com\",\"password\":\"Passw0rd!x\",\"name\":\"RL\"}";
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/register"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void sixthSignUpFromOneIpIs429Problem() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(register().statusCode()).as("request %d", i).isEqualTo(201);
        }
        var limited = register();
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(limited.body()).contains("rate-limited");
    }
}
