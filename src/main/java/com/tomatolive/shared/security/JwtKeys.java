package com.tomatolive.shared.security;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Builds the HS256 signing key from {@code JWT_SECRET}. Never yields an empty or weak key. */
public final class JwtKeys {

    public static final int MIN_SECRET_BYTES = 32;

    private JwtKeys() {}

    /**
     * The secret's UTF-8 bytes are the HMAC key (a base64 string of 32 random bytes is 44 bytes, so
     * it passes). A blank secret is an error in prod; elsewhere a random per-process key is used so
     * the app runs without config but tokens do not survive a restart.
     */
    public static SecretKey resolve(String secret, boolean prod) {
        boolean blank = secret == null || secret.isBlank();
        if (blank) {
            if (prod) {
                throw new IllegalStateException("JWT_SECRET must be set (at least " + MIN_SECRET_BYTES
                        + " bytes) when the 'prod' profile is active");
            }
            byte[] random = new byte[MIN_SECRET_BYTES];
            new SecureRandom().nextBytes(random);
            return new SecretKeySpec(random, "HmacSHA256");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET is too short: needs at least " + MIN_SECRET_BYTES + " bytes");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }
}
