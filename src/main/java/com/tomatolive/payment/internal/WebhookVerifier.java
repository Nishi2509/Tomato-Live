package com.tomatolive.payment.internal;

import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Verifies {@code X-Signature: t=<unix>,v1=<hex>} against the raw request bytes (ADR-0013).
 *
 * <p>400 for a missing or malformed header, 401 for a stale timestamp or a bad signature, 503 if
 * the server has no secret configured. The secret, header and body are never logged.
 */
@Component
class WebhookVerifier {

    private static final Logger log = LoggerFactory.getLogger(WebhookVerifier.class);
    private static final Pattern UNIX_SECONDS = Pattern.compile("\\d{1,15}");

    private final String secret;
    private final int toleranceSeconds;
    private final Clock clock;

    WebhookVerifier(AppProperties props, Clock clock, Environment env) {
        this.secret = props.webhook().secret();
        this.toleranceSeconds = props.webhook().toleranceSeconds();
        this.clock = clock;
        if (!hasSecret() && env.acceptsProfiles(Profiles.of("prod"))) {
            throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET must be set when the prod profile is active");
        }
    }

    private boolean hasSecret() {
        return secret != null && !secret.isBlank();
    }

    /** Signs a body with the server secret (used by the mock provider). */
    String sign(byte[] rawBody) {
        requireSecret();
        return WebhookSigner.header(secret, clock.instant().getEpochSecond(), rawBody);
    }

    /** @return the signed timestamp (unix seconds) when the signature is valid */
    long verify(String header, byte[] rawBody) {
        requireSecret();
        if (header == null || header.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "X-Signature header is required.");
        }
        String t = null;
        List<String> candidates = new ArrayList<>();
        for (String part : header.split(",")) {
            int eq = part.indexOf('=');
            if (eq < 0) {
                continue; // tolerate stray tokens and unknown keys
            }
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (key.equals("t")) {
                if (t != null) {
                    throw malformed();
                }
                t = value;
            } else if (key.equals("v1")) {
                candidates.add(value);
            }
        }
        if (t == null || !UNIX_SECONDS.matcher(t).matches() || candidates.isEmpty()) {
            throw malformed();
        }
        long signedAt = Long.parseLong(t);
        if (Math.abs(clock.instant().getEpochSecond() - signedAt) > toleranceSeconds) {
            throw new ApiException(ErrorCode.INVALID_SIGNATURE, "Webhook timestamp is outside the allowed tolerance.");
        }
        byte[] expected = WebhookSigner.mac(secret, t, rawBody);
        boolean match = false;
        for (String candidate : candidates) {
            byte[] decoded = decode(candidate);
            // Evaluate every candidate so timing does not reveal which one matched.
            match |= decoded != null && MessageDigest.isEqual(expected, decoded);
        }
        if (!match) {
            throw new ApiException(ErrorCode.INVALID_SIGNATURE, "Webhook signature is invalid.");
        }
        return signedAt;
    }

    private void requireSecret() {
        if (!hasSecret()) {
            log.error("Webhook verification refused: PAYMENT_WEBHOOK_SECRET is not configured");
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "Webhook verification is not configured.");
        }
    }

    private static byte[] decode(String hex) {
        try {
            return HexFormat.of().parseHex(hex);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static ApiException malformed() {
        return new ApiException(ErrorCode.BAD_REQUEST, "X-Signature must look like t=<unix seconds>,v1=<hex>.");
    }
}
