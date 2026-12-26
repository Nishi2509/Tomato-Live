package com.tomatolive.shared.security;

import com.tomatolive.shared.config.AppProperties;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stateless JWT resource server (ADR-0011). Route-level rules are coarse (public vs. authenticated);
 * per-role and ownership checks live on handlers and services.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
@Import({JwtConfig.class, CurrentActorWebConfig.class})
public class SecurityConfig {

    private static final String[] PUBLIC = {
        "/api/auth/login",
        "/api/auth/register",
        "/api/auth/register/restaurant",
        "/api/auth/register/rider",
        "/api/eval/**",
        "/api/payments/webhook",
        "/docs",
        "/docs/**",
        "/v3/api-docs",
        "/v3/api-docs/**",
        "/swagger-ui.html",
        "/swagger-ui/**",
        "/actuator/health",
        "/actuator/health/**",
        "/error"
    };

    /** The demo web UI (src/main/resources/static): the page and its assets, read-only and anonymous. */
    private static final String[] STATIC_UI = {"/", "/index.html", "/app/**"};

    @Bean
    ProblemAuthHandlers problemAuthHandlers(JsonMapper jsonMapper) {
        return new ProblemAuthHandlers(jsonMapper);
    }

    @Bean
    SecurityFilterChain apiFilterChain(
            HttpSecurity http, ProblemAuthHandlers problems, CorsConfigurationSource corsSource) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(c -> c.configurationSource(corsSource))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.requestMatchers(HttpMethod.OPTIONS, "/**")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, STATIC_UI)
                        .permitAll()
                        .requestMatchers(HttpMethod.HEAD, STATIC_UI)
                        .permitAll()
                        .requestMatchers(PUBLIC)
                        .permitAll()
                        .requestMatchers("/actuator/**", "/api/admin/**")
                        .hasRole(Role.ADMIN.name())
                        .anyRequest()
                        .authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .oauth2ResourceServer(o -> o.bearerTokenResolver(new TrackAwareBearerTokenResolver())
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems)
                        .jwt(j -> j.jwtAuthenticationConverter(jwtAuthenticationConverter())));
        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(AppProperties props) {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        List<String> origins = props.corsAllowedOrigins() == null
                ? List.of()
                : props.corsAllowedOrigins().stream()
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
        if (!origins.isEmpty()) {
            CorsConfiguration cors = new CorsConfiguration();
            cors.setAllowedOrigins(origins);
            cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
            cors.setAllowedHeaders(
                    List.of("Authorization", "Content-Type", "Accept", "Idempotency-Key", "X-Request-Id"));
            cors.setExposedHeaders(List.of("Location", "Idempotent-Replayed", "X-Trace-Id"));
            cors.setMaxAge(3600L);
            source.registerCorsConfiguration("/**", cors);
        }
        return source;
    }

    private static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            List<GrantedAuthority> authorities = new ArrayList<>();
            Role.parse(jwt.getClaim(TokenIssuer.CLAIM_ROLE))
                    .ifPresent(r -> authorities.add(new SimpleGrantedAuthority(r.authority())));
            return authorities;
        });
        return converter;
    }
}
