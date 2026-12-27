package com.tomatolive.identity.internal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The new password follows the sign-up rule; the current one is only bounded, like at login. */
record ChangePasswordRequest(
        @NotBlank @Size(max = Credentials.MAX_PASSWORD) String currentPassword,

        @NotBlank
        @Size(min = Credentials.MIN_PASSWORD, max = Credentials.MAX_PASSWORD)
        @Pattern(regexp = Credentials.PASSWORD_PATTERN, message = "must contain a letter and a digit")
        String newPassword) {}
