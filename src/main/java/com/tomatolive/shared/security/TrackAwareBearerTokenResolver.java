package com.tomatolive.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Standard Authorization header handling, plus {@code ?access_token=} on the SSE track route only
 * (browser EventSource cannot set headers). Everywhere else the query parameter is ignored, so it
 * can't leak a credential into logs of other routes.
 */
public class TrackAwareBearerTokenResolver implements BearerTokenResolver {

    private static final RequestMatcher TRACK =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/api/orders/*/track");

    private final DefaultBearerTokenResolver headerOnly = new DefaultBearerTokenResolver();
    private final DefaultBearerTokenResolver withQuery = new DefaultBearerTokenResolver();

    public TrackAwareBearerTokenResolver() {
        headerOnly.setAllowUriQueryParameter(false);
        withQuery.setAllowUriQueryParameter(true);
    }

    @Override
    public String resolve(HttpServletRequest request) {
        return (TRACK.matches(request) ? withQuery : headerOnly).resolve(request);
    }
}
