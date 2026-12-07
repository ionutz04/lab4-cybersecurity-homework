package eu.iground.lab4_cs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Optional;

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

import eu.iground.lab4_cs.ProxyProperties.Route;

/**
 * Requires a valid API key (header {@code proxy.auth.header-name}) on routes with
 * {@code require-api-key: true}. Missing or wrong keys get 401 Unauthorized.
 *
 * <p>Keys are compared as SHA-256 digests with {@link MessageDigest#isEqual}, which takes
 * the same time whichever byte differs and whatever the key's length. Only the digests are
 * kept in memory after startup, and a key is never written to the log.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(ApiKeyAuthFilter.class);

    private final RouteResolver routes;
    private final String headerName;
    private final List<byte[]> keyDigests;

    public ApiKeyAuthFilter(ProxyProperties properties, RouteResolver routes) {
        this.routes = routes;
        this.headerName = properties.auth().headerName();
        this.keyDigests = properties.auth().apiKeys().stream()
                .map(String::trim)
                .filter(k -> !k.isEmpty())
                .map(ApiKeyAuthFilter::sha256)
                .toList();
        boolean anyProtected = properties.routes().stream().anyMatch(Route::requireApiKey);
        if (anyProtected && keyDigests.isEmpty()) {
            throw new IllegalStateException(
                    "Some routes require an API key but proxy.auth.api-keys is empty (set PROXY_API_KEYS)");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        Optional<Route> route = routes.resolve(path);
        // Unknown routes and traversal attempts fall through to the controller (404 / 400).
        if (RouteResolver.isSuspiciousPath(path) || route.isEmpty() || !route.get().requireApiKey()) {
            chain.doFilter(request, response);
            return;
        }
        request.setAttribute(ProxyResponses.ROUTE, route.get().id());

        String presented = request.getHeader(headerName);
        if (presented == null || presented.isBlank()) {
            reject(request, response, "AUTH_MISSING", "Missing API key in header " + headerName + ".");
            return;
        }
        if (!isValid(presented.trim())) {
            reject(request, response, "AUTH_INVALID", "Invalid API key.");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isValid(String presented) {
        byte[] digest = sha256(presented);
        boolean match = false;
        for (byte[] known : keyDigests) {
            // No early exit: every key is compared.
            match |= MessageDigest.isEqual(digest, known);
        }
        return match;
    }

    private void reject(HttpServletRequest request, HttpServletResponse response, String outcome, String message)
            throws IOException {
        ProxyResponses.setOutcome(request, outcome);
        LOG.warn("Rejected: {} client={} method={} path={}", outcome, request.getRemoteAddr(), request.getMethod(),
                RequestLoggingFilter.safePath(request));
        response.setHeader("WWW-Authenticate", "ApiKey header=\"" + headerName + "\"");
        ProxyResponses.writeError(response, 401, "Unauthorized", message);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
