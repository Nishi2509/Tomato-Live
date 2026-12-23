package com.tomatolive.shared.security;

import java.util.Locale;
import java.util.Optional;

/** The four actor roles. The JWT {@code role} claim holds the enum name. */
public enum Role {
    CUSTOMER,
    RESTAURANT,
    RIDER,
    ADMIN;

    /** Spring Security authority string, for example {@code ROLE_RIDER}. */
    public String authority() {
        return "ROLE_" + name();
    }

    public static Optional<Role> parse(Object claim) {
        if (!(claim instanceof String s)) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(s.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
