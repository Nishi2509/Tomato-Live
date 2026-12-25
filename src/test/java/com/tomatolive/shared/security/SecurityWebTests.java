package com.tomatolive.shared.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.shared.ApiSliceTest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@ApiSliceTest
class SecurityWebTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenIssuer tokens;

    @Autowired
    JwtEncoder encoder;

    private String bearer(Role role) {
        return "Bearer " + tokens.issue(UUID.randomUUID(), role);
    }

    private ResultActions assertProblem(ResultActions r, int status, String code) throws Exception {
        return r.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://tomato-live/problems/" + code))
                .andExpect(jsonPath("$.title").isNotEmpty())
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.detail").isNotEmpty())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.trace_id").isNotEmpty());
    }

    @Test
    void noTokenIs401Problem() throws Exception {
        assertProblem(mvc.perform(get("/probe/any")), 401, "unauthorized")
                .andExpect(jsonPath("$.instance").value("/probe/any"))
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().exists("X-Trace-Id"));
    }

    @Test
    void garbageTokenIs401() throws Exception {
        assertProblem(mvc.perform(get("/probe/any").header("Authorization", "Bearer not.a.jwt")), 401, "unauthorized");
    }

    @Test
    void expiredTokenIs401() throws Exception {
        TokenIssuer past = new TokenIssuer(
                encoder, Clock.fixed(Instant.now().minus(Duration.ofHours(2)), ZoneOffset.UTC), Duration.ofHours(1));
        String expired = past.issue(UUID.randomUUID(), Role.CUSTOMER);
        assertProblem(mvc.perform(get("/probe/any").header("Authorization", "Bearer " + expired)), 401, "unauthorized");
    }

    @Test
    void validTokenPasses() throws Exception {
        mvc.perform(get("/probe/any").header("Authorization", bearer(Role.CUSTOMER)))
                .andExpect(status().isOk());
    }

    @Test
    void wrongRoleOnMethodSecuredEndpointIs403Problem() throws Exception {
        assertProblem(
                mvc.perform(get("/probe/admin").header("Authorization", bearer(Role.CUSTOMER))), 403, "forbidden");
        mvc.perform(get("/probe/admin").header("Authorization", bearer(Role.ADMIN)))
                .andExpect(status().isOk());
    }

    @Test
    void filterLevelDenialIs403Problem() throws Exception {
        // /actuator/** is admin-only in the URL rules; denied before any controller runs
        assertProblem(
                mvc.perform(get("/actuator/metrics").header("Authorization", bearer(Role.RIDER))), 403, "forbidden");
    }

    @Test
    void publicRoutesNeedNoToken() throws Exception {
        // not mapped in this slice, so 404 (not 401) proves the security layer let them through
        mvc.perform(get("/actuator/health")).andExpect(status().isNotFound());
        mvc.perform(get("/api/eval/actors")).andExpect(status().isNotFound());
        // sign-up is public (reaches the 404, not a 401) while admin restaurant creation is not
        mvc.perform(post("/api/auth/register")).andExpect(status().isNotFound());
        assertProblem(mvc.perform(post("/api/admin/restaurants")), 401, "unauthorized");
        assertProblem(
                mvc.perform(post("/api/admin/restaurants").header("Authorization", bearer(Role.CUSTOMER))),
                403,
                "forbidden");
    }

    @Test
    void demoUiIsServedAnonymouslyWhileTheApiStaysProtected() throws Exception {
        // MockMvc does not follow the welcome-page forward, so "/" is checked by status and target
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Tomato Live")));
        mvc.perform(get("/app/app.js")).andExpect(status().isOk());
        mvc.perform(get("/app/app.css")).andExpect(status().isOk());

        assertProblem(mvc.perform(get("/api/orders")), 401, "unauthorized");
        assertProblem(mvc.perform(get("/api/admin/dispatch/stats")), 401, "unauthorized");
        // only reads are open: other methods on the UI paths still need a token
        assertProblem(mvc.perform(post("/index.html")), 401, "unauthorized");
    }

    @Test
    void currentActorIsResolvedIntoControllers() throws Exception {
        UUID id = UUID.randomUUID();
        String token = tokens.issue(id, Role.RIDER);
        mvc.perform(get("/probe/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.role").value("RIDER"));
    }

    @Test
    void accessTokenQueryParamWorksOnTrackRouteOnly() throws Exception {
        UUID order = UUID.randomUUID();
        String token = tokens.issue(UUID.randomUUID(), Role.CUSTOMER);

        mvc.perform(get("/api/orders/{id}/track", order).queryParam("access_token", token))
                .andExpect(status().isOk());
        assertProblem(
                mvc.perform(get("/api/orders/{id}", order).queryParam("access_token", token)), 401, "unauthorized");
        assertProblem(mvc.perform(get("/probe/any").queryParam("access_token", token)), 401, "unauthorized");
    }

    @Test
    void trackRouteStillAcceptsHeaderAndRejectsBadQueryToken() throws Exception {
        UUID order = UUID.randomUUID();
        mvc.perform(get("/api/orders/{id}/track", order).header("Authorization", bearer(Role.CUSTOMER)))
                .andExpect(status().isOk());
        assertProblem(
                mvc.perform(get("/api/orders/{id}/track", order).queryParam("access_token", "garbage")),
                401,
                "unauthorized");
    }

    @Test
    void corsPreflightOnlyForAllowedOrigins() throws Exception {
        mvc.perform(options("/probe/any")
                        .header("Origin", "http://localhost:3000")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"));
        mvc.perform(options("/probe/any")
                        .header("Origin", "http://evil.example")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden());
    }
}
