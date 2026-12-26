package com.tomatolive.identity.internal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Locale;

/**
 * Customer sign-up body. There is deliberately no role field: unknown properties are ignored, so a
 * caller-supplied {@code role} never reaches the service, which always creates a CUSTOMER.
 */
record RegisterRequest(
        @NotBlank
        @Size(max = 254)
        @Email
        @Pattern(regexp = Credentials.EMAIL_PATTERN, message = "must be a valid email address")
        @Pattern(regexp = Credentials.NO_NUL, message = Credentials.NO_NUL_MESSAGE)
        String email,

        @NotBlank
        @Size(min = Credentials.MIN_PASSWORD, max = Credentials.MAX_PASSWORD)
        @Pattern(regexp = Credentials.PASSWORD_PATTERN, message = "must contain a letter and a digit")
        String password,

        @NotBlank @Size(max = 100) @Pattern(regexp = Credentials.NO_NUL, message = Credentials.NO_NUL_MESSAGE)
        String name,

        @DecimalMin("-90") @DecimalMax("90") Double homeLat,
        @DecimalMin("-180") @DecimalMax("180") Double homeLng) {

    RegisterRequest {
        // Normalised before validation so " Ann@Example.COM " is stored and checked as ann@example.com.
        email = email == null ? null : email.strip().toLowerCase(Locale.ROOT);
        name = name == null ? null : name.strip();
    }

    @jakarta.validation.constraints.AssertTrue(message = "home_lat and home_lng must be given together")
    boolean isHomeComplete() {
        return (homeLat == null) == (homeLng == null);
    }
}
