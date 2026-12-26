package com.tomatolive.identity.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/riders")
@Tag(name = "Admin")
class AdminRiderController {

    private final RegistrationService registration;

    AdminRiderController(RegistrationService registration) {
        this.registration = registration;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(
            summary = "Add a rider (ADMIN only)",
            description = "Creates an already approved RIDER login with capacity 2."
                    + " 400 invalid input, 401 anonymous, 403 not an admin, 409 email already registered.")
    AdminAccountResponse create(@Valid @RequestBody RegisterRiderRequest request) {
        return registration.registerRider(request);
    }
}
