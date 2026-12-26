package com.tomatolive.identity.internal;

import com.tomatolive.shared.security.CurrentActor;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
class AuthController {

    private final AuthService auth;
    private final RegistrationService registration;

    AuthController(AuthService auth, RegistrationService registration) {
        this.auth = auth;
        this.registration = registration;
    }

    @PostMapping("/login")
    LoginResponse login(@Valid @RequestBody LoginRequest request) {
        return auth.login(request);
    }

    /** Public sign-up; always a CUSTOMER. Replies like login, so the client is signed in straight away. */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    LoginResponse register(@Valid @RequestBody RegisterRequest request) {
        return registration.registerCustomer(request);
    }

    /** Public sign-up of a restaurant; it is PENDING until the admin approves it (REQ-023). */
    @PostMapping("/register/restaurant")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Sign up a restaurant (public, PENDING until approved)")
    LoginResponse registerRestaurant(@Valid @RequestBody RegisterRestaurantRequest request) {
        return registration.applyAsRestaurant(request);
    }

    /** Public sign-up of a rider; PENDING riders get no offers until approved (REQ-023). */
    @PostMapping("/register/rider")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Sign up a rider (public, PENDING until approved)")
    LoginResponse registerRider(@Valid @RequestBody RegisterRiderRequest request) {
        return registration.applyAsRider(request);
    }

    @GetMapping("/me")
    MeResponse me(CurrentActor actor) {
        return auth.me(actor);
    }
}
