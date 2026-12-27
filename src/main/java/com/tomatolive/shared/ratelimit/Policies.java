package com.tomatolive.shared.ratelimit;

import com.tomatolive.shared.ratelimit.RateLimitProperties.Limit;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpMethod;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** Maps a request to its rate-limit policy (ADR-0016). Everything outside {@code /api/**} is untouched. */
final class Policies {

    /** The policy a request falls under, and whether its bucket is per client IP rather than per principal. */
    record Match(String policy, boolean perIp) {}

    private record Rule(HttpMethod method, PathPattern pattern, Match match) {}

    static final Map<String, Limit> DEFAULT_LIMITS = Map.of(
            "login", new Limit(10, Duration.ofMinutes(1), 60),
            "register", new Limit(5, Duration.ofMinutes(1), 5),
            "support", new Limit(10, Duration.ofMinutes(1), 10),
            "ping", new Limit(2, Duration.ofSeconds(1), 30),
            "orders", new Limit(20, Duration.ofSeconds(1), 300),
            "webhook", new Limit(200, Duration.ofSeconds(1), 1000),
            "default", new Limit(50, Duration.ofSeconds(1), 200));

    private static final PathPatternParser PARSER = new PathPatternParser();

    private static final List<PathPattern> EXEMPT = List.of(parse("/api/eval/**"));
    private static final PathPattern TRACK = parse("/api/orders/*/track");

    // First match wins; the catch-all comes last.
    private static final List<Rule> RULES = List.of(
            rule(HttpMethod.POST, "/api/auth/login", "login", true),
            rule(HttpMethod.POST, "/api/auth/register", "register", true),
            rule(HttpMethod.POST, "/api/auth/register/*", "register", true),
            // Guesses the current password, so as strict as login, but per signed-in user.
            rule(HttpMethod.POST, "/api/me/password", "login", false),
            rule(HttpMethod.POST, "/api/support/ask", "support", false),
            rule(HttpMethod.POST, "/api/riders/*/location", "ping", false),
            rule(HttpMethod.POST, "/api/orders", "orders", false),
            rule(HttpMethod.POST, "/api/payments/webhook", "webhook", true),
            rule(null, "/api/**", "default", false));

    private Policies() {}

    /** Empty when the request is exempt or not an API route. */
    static Optional<Match> resolve(String method, String path) {
        var container = org.springframework.http.server.PathContainer.parsePath(path);
        if (!PARSER.parse("/api/**").matches(container)) {
            return Optional.empty();
        }
        for (PathPattern exempt : EXEMPT) {
            if (exempt.matches(container)) {
                return Optional.empty();
            }
        }
        // The SSE stream is one long connection; it must not eat the customer's bucket.
        if ("GET".equals(method) && TRACK.matches(container)) {
            return Optional.empty();
        }
        for (Rule rule : RULES) {
            if ((rule.method() == null || rule.method().name().equals(method))
                    && rule.pattern().matches(container)) {
                return Optional.of(rule.match());
            }
        }
        return Optional.empty();
    }

    private static Rule rule(HttpMethod method, String pattern, String policy, boolean perIp) {
        return new Rule(method, parse(pattern), new Match(policy, perIp));
    }

    private static PathPattern parse(String pattern) {
        return PARSER.parse(pattern);
    }
}
