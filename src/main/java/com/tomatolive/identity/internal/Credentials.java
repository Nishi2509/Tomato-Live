package com.tomatolive.identity.internal;

import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Shared credential rules for sign-up and admin-created restaurant accounts. */
final class Credentials {

    static final String EMAIL_PATTERN = "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$";
    static final String PASSWORD_PATTERN = "^(?=.*\\p{L})(?=.*\\d).*$";
    /** Postgres rejects NUL in text, so it must be a field error rather than a failed insert. */
    static final String NO_NUL = "[^\\x00]*";

    static final String NO_NUL_MESSAGE = "must not contain NUL characters";
    static final int MIN_PASSWORD = 8;
    static final int MAX_PASSWORD = 72;

    private Credentials() {}

    /** BCrypt reads only the first 72 bytes; multi-byte characters can exceed that within 72 chars. */
    static void requireBcryptSafe(String password) {
        requireBcryptSafe(password, "password");
    }

    static void requireBcryptSafe(String password, String field) {
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD) {
            throw new ApiException(
                    ErrorCode.VALIDATION_FAILED,
                    "Request validation failed.",
                    List.of(Map.of("field", field, "message", "must be at most 72 bytes")));
        }
    }
}
