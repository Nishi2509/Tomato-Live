package com.tomatolive.shared.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

/**
 * Mints HS256 access tokens (ADR-0011). Used by login (default TTL) and by the eval hook (longer
 * TTL). Claims: sub and actor_id = actor UUID, role, iss, iat, exp.
 */
public class TokenIssuer {

    public static final String ISSUER = "tomato-live";
    public static final String CLAIM_ROLE = "role";
    public static final String CLAIM_ACTOR_ID = "actor_id";

    private final JwtEncoder encoder;
    private final Clock clock;
    private final Duration defaultTtl;

    public TokenIssuer(JwtEncoder encoder, Clock clock, Duration defaultTtl) {
        this.encoder = encoder;
        this.clock = clock;
        this.defaultTtl = defaultTtl;
    }

    public String issue(UUID actorId, Role role) {
        return issue(actorId, role, defaultTtl);
    }

    public String issue(UUID actorId, Role role, Duration ttl) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(actorId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .claim(CLAIM_ROLE, role.name())
                .claim(CLAIM_ACTOR_ID, actorId.toString())
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    /** Default lifetime, for the login response's {@code expires_in}. */
    public Duration defaultTtl() {
        return defaultTtl;
    }
}
