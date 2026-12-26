package com.tomatolive.identity.internal;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Locale;

/** A rider account, used by self-registration and by the admin. A blank phone counts as not given. */
record RegisterRiderRequest(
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

        @Pattern(regexp = "\\+?[0-9]{7,15}", message = "must be 7 to 15 digits, optionally starting with +")
        String phone) {

    RegisterRiderRequest {
        email = email == null ? null : email.strip().toLowerCase(Locale.ROOT);
        name = name == null ? null : name.strip();
        phone = phone == null || phone.isBlank() ? null : phone.strip();
    }
}
