package eu.iground.lab4_cs;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Applies the token bucket per client IP, before authentication, so that guessing API keys
 * is throttled too. Refused requests get 429 Too Many Requests with Retry-After.
 *
 * <p>The client IP is the TCP peer address. X-Forwarded-For is ignored here: the proxy is the
 * edge, and a client could put anything in that header.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(RateLimitFilter.class);

    private final boolean enabled;
    private final TokenBucketRateLimiter limiter;

    public RateLimitFilter(ProxyProperties properties) {
        ProxyProperties.RateLimit cfg = properties.rateLimit();
        this.enabled = cfg.enabled();
        this.limiter = new TokenBucketRateLimiter(cfg.capacity(), cfg.refillTokens(), cfg.refillPeriod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!enabled) {
            chain.doFilter(request, response);
            return;
        }
        String client = request.getRemoteAddr();
        TokenBucketRateLimiter.Decision decision = limiter.tryAcquire(client);
        response.setHeader("X-RateLimit-Limit", Long.toString(limiter.capacity()));
        response.setHeader("X-RateLimit-Remaining", Long.toString(decision.remaining()));
        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }
        ProxyResponses.setOutcome(request, "RATE_LIMITED");
        LOG.warn("Rejected: rate limit exceeded client={} method={} path={} retryAfterSeconds={}",
                client, request.getMethod(), RequestLoggingFilter.safePath(request), decision.retryAfterSeconds());
        response.setHeader("Retry-After", Long.toString(decision.retryAfterSeconds()));
        ProxyResponses.writeError(response, 429, "Too Many Requests",
                "Rate limit exceeded. Retry after " + decision.retryAfterSeconds() + " second(s).");
    }
}
