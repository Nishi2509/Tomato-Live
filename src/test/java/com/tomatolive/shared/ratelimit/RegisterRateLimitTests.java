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
        return register("");
    }

    private HttpResponse<String> register(String suffix) throws Exception {
        String body = "{\"email\":\"rl-" + UUID.randomUUID()
                + "@example.com\",\"password\":\"Passw0rd!x\",\"name\":\"RL\",\"lat\":12.9,\"lng\":77.6}";
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/register" + suffix))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void sixthSignUpFromOneIpIs429Problem() throws Exception {
        NOW.addAndGet(120_000); // a full bucket, whichever test ran first
        for (int i = 0; i < 5; i++) {
            assertThat(register().statusCode()).as("request %d", i).isEqualTo(201);
        }
        var limited = register();
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(limited.body()).contains("rate-limited");
    }

    @Test
    void restaurantAndRiderSignUpShareTheCustomerSignUpLimit() throws Exception {
        NOW.addAndGet(120_000);
        for (String suffix : new String[] {"/restaurant", "/rider", "/restaurant", "/rider", ""}) {
            assertThat(register(suffix).statusCode()).as("sign-up %s", suffix).isEqualTo(201);
        }
        assertThat(register("/rider").statusCode()).isEqualTo(429);
        assertThat(register("/restaurant").statusCode()).isEqualTo(429);
    }
}
