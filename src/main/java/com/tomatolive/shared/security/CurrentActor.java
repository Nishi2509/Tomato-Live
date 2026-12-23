package com.tomatolive.shared.security;

import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The authenticated caller: actor id (JWT sub) and role. Controllers can take it as a method
 * parameter; services can call {@link #require()}.
 */
public record CurrentActor(UUID id, Role role) {

    public boolean is(Role r) {
        return role == r;
    }

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }

    public static CurrentActor require() {
        return from(SecurityContextHolder.getContext().getAuthentication());
    }

    public static CurrentActor from(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            try {
                UUID id = UUID.fromString(jwt.getSubject());
                var role = Role.parse(jwt.getClaim(TokenIssuer.CLAIM_ROLE));
                if (role.isPresent()) {
                    return new CurrentActor(id, role.get());
                }
            } catch (IllegalArgumentException | NullPointerException e) {
                // fall through: a token without a usable subject is not an actor
            }
        }
        throw new ApiException(ErrorCode.UNAUTHORIZED, "Authentication is required.");
    }
}
