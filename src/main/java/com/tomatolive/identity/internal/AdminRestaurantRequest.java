package com.tomatolive.identity.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

/** Admin-created restaurant: login credentials, location, prep time and an optional starter menu. */
record AdminRestaurantRequest(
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

        @NotNull @DecimalMin("-85.05") @DecimalMax("85.05") Double lat,
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng,
        @Min(1) @Max(120) Integer defaultPrepMinutes,
        @Size(max = 50) List<@Valid Item> menuItems) {

    static final int DEFAULT_PREP_MINUTES = 15;

    AdminRestaurantRequest {
        email = email == null ? null : email.strip().toLowerCase(Locale.ROOT);
        name = name == null ? null : name.strip();
    }

    record Item(
            @NotBlank @Size(max = 100) @Pattern(regexp = Credentials.NO_NUL, message = Credentials.NO_NUL_MESSAGE)
            String name,

            @NotNull @Positive @DecimalMax("100000") @Digits(integer = 6, fraction = 2)
            BigDecimal price) {

        Item {
            name = name == null ? null : name.strip();
        }
    }
}
