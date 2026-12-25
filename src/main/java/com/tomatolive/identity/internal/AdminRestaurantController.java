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
@RequestMapping("/api/admin/restaurants")
@Tag(name = "Admin")
class AdminRestaurantController {

    private final RegistrationService registration;

    AdminRestaurantController(RegistrationService registration) {
        this.registration = registration;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(
            summary = "Register a restaurant (ADMIN only)",
            description = "Creates a RESTAURANT login plus the restaurant row and an optional starter menu."
                    + " 400 invalid input, 401 anonymous, 403 not an admin, 409 email already registered.")
    AdminRestaurantResponse create(@Valid @RequestBody AdminRestaurantRequest request) {
        return registration.registerRestaurant(request);
    }
}
