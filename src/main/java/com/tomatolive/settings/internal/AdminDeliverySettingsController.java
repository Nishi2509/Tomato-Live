package com.tomatolive.settings.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/settings/delivery")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin")
class AdminDeliverySettingsController {

    private final DeliverySettingsService settings;

    AdminDeliverySettingsController(DeliverySettingsService settings) {
        this.settings = settings;
    }

    @GetMapping
    @Operation(summary = "Read the delivery radius in km (ADMIN only)")
    DeliverySettingsBody get() {
        return new DeliverySettingsBody(settings.maxDeliveryKm());
    }

    @PutMapping
    @Operation(
            summary = "Change the delivery radius in km (ADMIN only)",
            description = "1 to 100, decimals allowed. Applies at once and survives restarts."
                    + " 400 invalid input, 401 anonymous, 403 not an admin.")
    DeliverySettingsBody put(@Valid @RequestBody DeliverySettingsBody request) {
        settings.update(request.maxDeliveryKm());
        return get();
    }
}
