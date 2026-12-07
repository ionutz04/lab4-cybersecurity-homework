package eu.iground.lab4_cs;

import java.io.IOException;
import java.time.Instant;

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
 * Outermost filter: one access-log line per request, whatever happened to it, and a last
 * line of defence so that no exception escapes to the container.
 *
 * <p>The line holds timestamp, client IP, method, path, status, duration, route and outcome.
 * It never holds headers or the query string, so API keys (or anything else a client puts
 * there) cannot end up in the log.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger ACCESS = LoggerFactory.getLogger("eu.iground.lab4_cs.access");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Instant start = Instant.now();
        long startNanos = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } catch (Exception e) {
            // Anything a later stage failed to handle: answer 500, keep the proxy alive.
            ProxyResponses.setOutcome(request, "INTERNAL_ERROR");
            ACCESS.error("Unhandled error for {} {}: {}", request.getMethod(), safePath(request),
                    e.getClass().getSimpleName());
            ProxyResponses.writeError(response, 500, "Internal Server Error", "The proxy could not process the request.");
        } finally {
            log(request, response, start, (System.nanoTime() - startNanos) / 1_000_000);
        }
    }

    private void log(HttpServletRequest request, HttpServletResponse response, Instant start, long millis) {
        int status = response.getStatus();
        Object outcome = request.getAttribute(ProxyResponses.OUTCOME);
        Object route = request.getAttribute(ProxyResponses.ROUTE);
        String line = "timestamp={} client={} method={} path={} status={} durationMs={} route={} outcome={}";
        Object[] args = {start, request.getRemoteAddr(), request.getMethod(), safePath(request), status, millis,
                route == null ? "-" : route, outcome == null ? "-" : outcome};
        if (status >= 500) {
            ACCESS.error(line, args);
        } else if (status >= 400) {
            ACCESS.warn(line, args);
        } else {
            ACCESS.info(line, args);
        }
    }

    /** Request path without the query string, with control characters replaced (no log forging). */
    static String safePath(HttpServletRequest request) {
        return request.getRequestURI().replaceAll("\\p{Cntrl}", "?");
    }
}
