package com.tomatolive.shared.ratelimit;

import com.tomatolive.shared.ratelimit.RateLimitProperties.Limit;
import com.tomatolive.shared.ratelimit.RedisTokenBucket.Decision;
import com.tomatolive.shared.web.ErrorCode;
import com.tomatolive.shared.web.Problems;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Token-bucket rate limiting (ADR-0016). Registered after the Spring Security chain (order -100)
 * and the TraceIdFilter, so the JWT principal is known and 429 bodies carry the trace id.
 * Fails open: if Redis is unavailable the request is allowed.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    /** After Spring Security's filter chain (SecurityProperties.DEFAULT_FILTER_ORDER = -100). */
    public static final int ORDER = -50;

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final long WARN_INTERVAL_MS = 60_000;

    private final RedisTokenBucket bucket;
    private final RateLimitProperties props;
    private final RateLimitTimeSource timeSource;
    private final MeterRegistry meters;
    private final JsonMapper mapper;
    private final Clock clock;
    private final AtomicLong lastWarnAt = new AtomicLong(Long.MIN_VALUE);

    public RateLimitFilter(
            RedisTokenBucket bucket,
            RateLimitProperties props,
            RateLimitTimeSource timeSource,
            MeterRegistry meters,
            JsonMapper mapper,
            Clock clock) {
        this.bucket = bucket;
        this.props = props;
        this.timeSource = timeSource;
        this.meters = meters;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var match = Policies.resolve(request.getMethod(), request.getRequestURI());
        if (match.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        String policy = match.get().policy();
        Limit limit = props.limit(policy);

        Decision decision;
        try {
            decision = bucket.tryAcquire(
                    key(policy, match.get().perIp(), request),
                    limit.perSecond(),
                    limit.burst(),
                    timeSource.nowMillis());
        } catch (RuntimeException e) {
            warnFailOpen(e);
            chain.doFilter(request, response);
            return;
        }

        response.setHeader("X-RateLimit-Limit", Integer.toString(limit.burst()));
        response.setHeader("X-RateLimit-Remaining", Long.toString(decision.remaining()));
        response.setHeader("X-RateLimit-Reset", Long.toString(seconds(decision.resetMs())));
        response.setHeader("RateLimit-Limit", Integer.toString(limit.burst()));
        response.setHeader("RateLimit-Remaining", Long.toString(decision.remaining()));

        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }
        Counter.builder("ratelimit.rejections")
                .tag("policy", policy)
                .register(meters)
                .increment();
        long retryAfter = Math.max(1, seconds(decision.retryAfterMs()));
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
        ProblemDetail pd = Problems.of(
                ErrorCode.RATE_LIMITED, "Rate limit exceeded. Retry in " + retryAfter + " second(s).", request);
        response.setStatus(pd.getStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getOutputStream(), Problems.toMap(pd));
    }

    private static String key(String policy, boolean perIp, HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!perIp && auth instanceof JwtAuthenticationToken jwt && auth.isAuthenticated()) {
            return "rl:" + policy + ":" + jwt.getName();
        }
        return "rl:" + policy + ":ip:" + clientIp(request);
    }

    /**
     * The last X-Forwarded-For entry is the one the trusted proxy (Caddy) appended; earlier entries
     * are client-supplied and spoofable.
     */
    static String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String last = xff.substring(xff.lastIndexOf(',') + 1).trim();
            if (!last.isEmpty()) {
                return last;
            }
        }
        return request.getRemoteAddr();
    }

    private static long seconds(long millis) {
        return (millis + 999) / 1000;
    }

    private void warnFailOpen(RuntimeException e) {
        long now = clock.millis();
        long last = lastWarnAt.get();
        if ((last == Long.MIN_VALUE || now - last >= WARN_INTERVAL_MS) && lastWarnAt.compareAndSet(last, now)) {
            log.warn("Rate limiter unavailable, allowing requests (fail open): {}", e.toString());
        }
    }
}
