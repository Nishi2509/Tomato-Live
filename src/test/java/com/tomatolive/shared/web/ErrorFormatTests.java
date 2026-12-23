package com.tomatolive.shared.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomatolive.shared.ApiSliceTest;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@ApiSliceTest
class ErrorFormatTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenIssuer tokens;

    private ResultActions call(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + tokens.issue(UUID.randomUUID(), Role.CUSTOMER)));
    }

    private ResultActions assertShape(ResultActions r, int status, String code) throws Exception {
        return r.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://tomato-live/problems/" + code))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.title").isNotEmpty())
                .andExpect(jsonPath("$.instance").isNotEmpty())
                .andExpect(jsonPath("$.trace_id").isNotEmpty());
    }

    @Test
    void validationFailureListsFieldErrorsInSnakeCase() throws Exception {
        ResultActions r = call(post("/probe/body")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"customer_name\":\"\",\"quantity\":0}"));
        assertShape(r, 400, "validation-failed")
                .andExpect(jsonPath("$.errors.length()").value(2))
                .andExpect(jsonPath("$.errors[?(@.field=='customer_name')].message")
                        .isNotEmpty())
                .andExpect(jsonPath("$.errors[?(@.field=='customer_name')].rejected_value")
                        .value(""))
                .andExpect(jsonPath("$.errors[?(@.field=='quantity')].rejected_value")
                        .value(0));
    }

    @Test
    void malformedJsonIs400WithSameShapeAndNoParserLeak() throws Exception {
        assertShape(
                        call(post("/probe/body")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"customer_name\": ")),
                        400,
                        "malformed-request")
                .andExpect(jsonPath("$.detail").value("Request body is missing or is not valid JSON."));
    }

    @Test
    void badUuidPathVariableIs400WithErrors() throws Exception {
        assertShape(call(get("/probe/items/not-a-uuid")), 400, "invalid-parameter")
                .andExpect(jsonPath("$.errors[0].field").value("id"))
                .andExpect(jsonPath("$.errors[0].message").isNotEmpty())
                .andExpect(jsonPath("$.errors[0].rejected_value").value("not-a-uuid"));
    }

    @Test
    void apiExceptionKeepsItsCodeAndStatus() throws Exception {
        assertShape(call(get("/probe/conflict")), 409, "illegal-transition")
                .andExpect(jsonPath("$.detail").value("READY -> PLACED is not allowed."));
    }

    @Test
    void unknownRouteIs404Problem() throws Exception {
        assertShape(call(get("/probe/nope")), 404, "not-found");
    }

    @Test
    void wrongMethodIs405Problem() throws Exception {
        assertShape(call(post("/probe/any")), 405, "method-not-allowed");
    }

    @Test
    void transientBackendFailureIs503WithRetryAfter() throws Exception {
        assertShape(call(get("/probe/redis-timeout")), 503, "service-unavailable")
                .andExpect(header().string("Retry-After", "1"));
    }

    @Test
    void unexpectedExceptionIs500WithoutLeakingInternals() throws Exception {
        assertShape(call(get("/probe/boom")), 500, "internal-error")
                .andExpect(content().string(not(containsString("secret internal detail"))));
    }

    @Test
    void errorOnSseRouteStillComesBackAsProblemJson() throws Exception {
        assertShape(
                call(get("/api/orders/not-a-uuid/track").accept(MediaType.TEXT_EVENT_STREAM)),
                400,
                "invalid-parameter");
    }

    @Test
    void incomingRequestIdBecomesTraceId() throws Exception {
        mvc.perform(get("/probe/any").header("X-Request-Id", "req-123"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.trace_id").value("req-123"))
                .andExpect(header().string("X-Trace-Id", "req-123"));
    }
}
