package com.tomatolive.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

class TokenIssuerTests {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private final SecretKey key = JwtKeys.resolve("0123456789abcdef0123456789abcdef", true);
    private final TokenIssuer issuer = new TokenIssuer(
            new NimbusJwtEncoder(new ImmutableSecret<>(key)), Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(24));

    private NimbusJwtDecoder decoder(SecretKey k) {
        NimbusJwtDecoder d = NimbusJwtDecoder.withSecretKey(k)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        // no time validation here: the fixed clock is in the past
        d.setJwtValidator(jwt -> OAuth2TokenValidatorResult.success());
        return d;
    }

    @Test
    void roundTripCarriesSubjectRoleAndTimes() {
        UUID id = UUID.randomUUID();
        Jwt jwt = decoder(key).decode(issuer.issue(id, Role.RIDER));

        assertThat(jwt.getSubject()).isEqualTo(id.toString());
        assertThat(jwt.<String>getClaim("actor_id")).isEqualTo(id.toString());
        assertThat(jwt.<String>getClaim("role")).isEqualTo("RIDER");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("tomato-live");
        assertThat(jwt.getIssuedAt()).isEqualTo(NOW);
        assertThat(jwt.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
        assertThat(jwt.getHeaders()).containsEntry("alg", "HS256");
    }

    @Test
    void explicitTtlOverridesDefault() {
        Jwt jwt = decoder(key).decode(issuer.issue(UUID.randomUUID(), Role.CUSTOMER, Duration.ofDays(7)));
        assertThat(jwt.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() {
        SecretKey other = JwtKeys.resolve("ffffffffffffffffffffffffffffffff", true);
        String token = issuer.issue(UUID.randomUUID(), Role.ADMIN);
        assertThatThrownBy(() -> decoder(other).decode(token)).isInstanceOf(BadJwtException.class);
    }

    @Test
    void roleParsingIsLenientAboutCaseButRejectsUnknown() {
        assertThat(Role.parse("rider")).contains(Role.RIDER);
        assertThat(Role.parse("SUPERUSER")).isEmpty();
        assertThat(Role.parse(null)).isEmpty();
        assertThat(Role.ADMIN.authority()).isEqualTo("ROLE_ADMIN");
    }
}
