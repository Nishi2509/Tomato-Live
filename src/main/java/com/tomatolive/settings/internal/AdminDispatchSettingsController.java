package com.tomatolive.settings.internal;

import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import com.tomatolive.shared.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/settings/dispatch")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin")
class AdminDispatchSettingsController {

    private final DispatchSettingsService settings;

    AdminDispatchSettingsController(DispatchSettingsService settings) {
        this.settings = settings;
    }

    @GetMapping
    @Operation(summary = "Read the rider search radius steps in km (ADMIN only)")
    DispatchSettingsBody get() {
        return new DispatchSettingsBody(
                settings.radiusStepsMeters().stream().map(m -> m / 1000.0).toList());
    }

    @PutMapping
    @Operation(
            summary = "Change the rider search radius steps in km (ADMIN only)",
            description = "1 to 5 strictly ascending values from 0.5 to 20, decimals allowed (rounded to whole"
                    + " metres). Applies to the next dispatch attempt and survives restarts."
                    + " 400 invalid input, 401 anonymous, 403 not an admin.")
    DispatchSettingsBody put(@Valid @RequestBody DispatchSettingsBody request) {
        List<Integer> stepsM = request.radiusStepsKm().stream()
                .map(km -> (int) Math.round(km * 1000))
                .toList();
        // Range and count are checked by the annotations; only the order is left.
        if (!DispatchSettingsService.valid(stepsM)) {
            throw new ApiException(
                    ErrorCode.VALIDATION_FAILED,
                    "The radius steps must be strictly ascending.",
                    List.of(Problems.fieldError(
                            "radius_steps_km", "must be strictly ascending", request.radiusStepsKm())));
        }
        settings.update(stepsM);
        return get();
    }
}
