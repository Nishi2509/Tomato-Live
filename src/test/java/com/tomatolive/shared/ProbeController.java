package com.tomatolive.shared;

import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * Test-only endpoints. Only active under the {@value #PROFILE} profile, so component scanning
 * never exposes it in the full-application tests; slice tests activate the profile.
 */
@Controller
@Profile(ProbeController.PROFILE)
@ResponseBody
public class ProbeController {

    public static final String PROFILE = "web-probe";

    public record Body(
            @NotBlank String customerName, @Min(1) int quantity) {}

    @GetMapping("/probe/any")
    Map<String, String> any() {
        return Map.of("ok", "true");
    }

    @GetMapping("/probe/me")
    Map<String, String> me(CurrentActor actor) {
        return Map.of("id", actor.id().toString(), "role", actor.role().name());
    }

    @GetMapping("/probe/admin")
    @PreAuthorize("hasRole('ADMIN')")
    Map<String, String> admin() {
        return Map.of("ok", "admin");
    }

    @PostMapping("/probe/body")
    Map<String, String> body(@Valid @RequestBody Body body) {
        return Map.of("ok", body.customerName());
    }

    @GetMapping("/probe/items/{id}")
    Map<String, String> item(@PathVariable UUID id) {
        return Map.of("id", id.toString());
    }

    @GetMapping("/probe/conflict")
    void conflict() {
        throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "READY -> PLACED is not allowed.");
    }

    @GetMapping("/probe/redis-timeout")
    String redisTimeout() {
        throw new org.springframework.dao.QueryTimeoutException("Redis command timed out");
    }

    @GetMapping("/probe/boom")
    void boom() {
        throw new IllegalStateException("secret internal detail");
    }

    @GetMapping("/api/orders/{id}")
    Map<String, String> order(@PathVariable UUID id) {
        return Map.of("id", id.toString());
    }

    @GetMapping("/api/orders/{id}/track")
    Map<String, String> track(@PathVariable UUID id) {
        return Map.of("track", id.toString());
    }
}
