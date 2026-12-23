package com.tomatolive.shared.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.tomatolive.shared.config.AppProperties;
import java.time.Clock;
import javax.crypto.SecretKey;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Signing key, encoder, decoder and {@link TokenIssuer}. Fails fast on a bad secret. */
@Configuration(proxyBeanMethods = false)
class JwtConfig {

    @Bean
    SecretKey jwtSecretKey(AppProperties props, Environment env) {
        return JwtKeys.resolve(props.jwt().secret(), env.acceptsProfiles(Profiles.of("prod")));
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSecretKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSecretKey));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSecretKey) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSecretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(TokenIssuer.ISSUER), actorClaimsValidator()));
        return decoder;
    }

    @Bean
    TokenIssuer tokenIssuer(JwtEncoder jwtEncoder, Clock clock, AppProperties props) {
        return new TokenIssuer(jwtEncoder, clock, props.jwt().ttl());
    }

    /** A token whose subject is not a UUID or whose role is unknown is rejected as invalid. */
    private static OAuth2TokenValidator<Jwt> actorClaimsValidator() {
        return jwt -> {
            try {
                java.util.UUID.fromString(jwt.getSubject());
                if (Role.parse(jwt.getClaim(TokenIssuer.CLAIM_ROLE)).isPresent()) {
                    return OAuth2TokenValidatorResult.success();
                }
            } catch (IllegalArgumentException | NullPointerException e) {
                // fall through to failure
            }
            return OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Token has no valid subject or role", null));
        };
    }
}
