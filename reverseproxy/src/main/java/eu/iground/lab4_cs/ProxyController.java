package eu.iground.lab4_cs;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import eu.iground.lab4_cs.ProxyProperties.Route;

/**
 * Forwards every request that got past the filters to the backend of its route, and copies
 * the backend's status, headers and body back to the client.
 *
 * <p>Failures are answered by the proxy: 404 for no route, 400 for a path that tries to
 * leave its route, 413 for an oversized body, 502 when the backend cannot be reached and
 * 504 when it does not answer in time.
 */
@Controller
public class ProxyController {

    private static final Logger LOG = LoggerFactory.getLogger(ProxyController.class);

    /** Hop-by-hop headers (RFC 9110 §7.6.1): they describe one connection and are never forwarded. */
    private static final Set<String> HOP_BY_HOP = Set.of(
            "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
            "te", "trailer", "transfer-encoding", "upgrade", "proxy-connection");

    /** Headers the proxy sets itself, or that java.net.http refuses to have set. */
    private static final Set<String> NOT_COPIED_TO_BACKEND = Set.of(
            "host", "content-length", "expect",
            "x-forwarded-for", "x-forwarded-proto", "x-forwarded-host", "x-forwarded-port", "forwarded");

    private final RouteResolver routes;
    private final HttpClient client;
    private final ProxyProperties properties;
    private final String apiKeyHeader;

    public ProxyController(RouteResolver routes, ProxyProperties properties) {
        this.routes = routes;
        this.properties = properties;
        this.apiKeyHeader = properties.auth().headerName().toLowerCase(Locale.ROOT);
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                // Redirects go back to the client, which is the one that should follow them.
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @RequestMapping("/**")
    public void proxy(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String rawPath = request.getRequestURI();

        if (RouteResolver.isSuspiciousPath(rawPath)) {
            ProxyResponses.setOutcome(request, "BAD_PATH");
            ProxyResponses.writeError(response, 400, "Bad Request", "Path traversal is not allowed.");
            return;
        }
        Optional<Route> match = routes.resolve(rawPath);
        if (match.isEmpty()) {
            ProxyResponses.setOutcome(request, "NO_ROUTE");
            ProxyResponses.writeError(response, 404, "Not Found", "No route is configured for this path.");
            return;
        }
        Route route = match.get();
        request.setAttribute(ProxyResponses.ROUTE, route.id());

        byte[] body;
        try (InputStream in = request.getInputStream()) {
            long limit = properties.maxRequestBody().toBytes();
            body = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, limit + 1));
            if (body.length > limit) {
                ProxyResponses.setOutcome(request, "BODY_TOO_LARGE");
                ProxyResponses.writeError(response, 413, "Content Too Large", "The request body is too large.");
                return;
            }
        }

        URI target = targetUri(route, rawPath, request.getQueryString());
        HttpRequest backendRequest = buildBackendRequest(request, target, body);

        HttpResponse<InputStream> backendResponse;
        try {
            backendResponse = client.send(backendRequest, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpConnectTimeoutException | ConnectException e) {
            backendUnavailable(request, response, route, "BACKEND_UNAVAILABLE", 502, e);
            return;
        } catch (HttpTimeoutException e) {
            backendUnavailable(request, response, route, "BACKEND_TIMEOUT", 504, e);
            return;
        } catch (IOException e) {
            backendUnavailable(request, response, route, "BACKEND_ERROR", 502, e);
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            backendUnavailable(request, response, route, "BACKEND_ERROR", 502, e);
            return;
        }

        ProxyResponses.setOutcome(request, "FORWARDED");
        copyResponse(route, request, backendResponse, response);
    }

    private static URI targetUri(Route route, String rawPath, String rawQuery) {
        String base = route.targetUrl().endsWith("/")
                ? route.targetUrl().substring(0, route.targetUrl().length() - 1)
                : route.targetUrl();
        String uri = base + RouteResolver.backendPath(route, rawPath);
        if (rawQuery != null && !rawQuery.isEmpty()) {
            uri += "?" + rawQuery;
        }
        return URI.create(uri);
    }

    private HttpRequest buildBackendRequest(HttpServletRequest request, URI target, byte[] body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(target).timeout(properties.readTimeout());

        Set<String> connectionTokens = connectionTokens(request.getHeaders("Connection"));
        for (String name : Collections.list(request.getHeaderNames())) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (HOP_BY_HOP.contains(lower) || NOT_COPIED_TO_BACKEND.contains(lower)
                    || connectionTokens.contains(lower) || lower.equals(apiKeyHeader)) {
                // The API key is for the proxy only; the backend never sees it.
                continue;
            }
            for (String value : Collections.list(request.getHeaders(name))) {
                builder.header(name, value);
            }
        }

        String host = request.getHeader("Host");
        builder.header("X-Forwarded-For", request.getRemoteAddr());
        builder.header("X-Forwarded-Proto", request.getScheme());
        builder.header("X-Forwarded-Port", Integer.toString(request.getServerPort()));
        if (host != null) {
            builder.header("X-Forwarded-Host", host);
        }

        HttpRequest.BodyPublisher publisher = body.length == 0
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body);
        return builder.method(request.getMethod(), publisher).build();
    }

    private void copyResponse(Route route, HttpServletRequest request, HttpResponse<InputStream> backend,
            HttpServletResponse response) throws IOException {
        response.setStatus(backend.statusCode());

        Map<String, List<String>> headers = backend.headers().map();
        Set<String> connectionTokens = connectionTokens(
                Collections.enumeration(headers.getOrDefault("connection", List.of())));
        for (Map.Entry<String, List<String>> header : headers.entrySet()) {
            String lower = header.getKey().toLowerCase(Locale.ROOT);
            if (lower.startsWith(":") || HOP_BY_HOP.contains(lower) || connectionTokens.contains(lower)) {
                continue;
            }
            for (String value : header.getValue()) {
                if (lower.equals("location")) {
                    value = rewriteLocation(route, request, value);
                }
                response.addHeader(header.getKey(), value);
            }
        }

        try (InputStream in = backend.body(); OutputStream out = response.getOutputStream()) {
            in.transferTo(out);
        } catch (IOException e) {
            // Status and headers are already sent; all that is left is to stop cleanly.
            LOG.warn("Response from route={} interrupted while streaming: {}", route.id(), e.getClass().getSimpleName());
        }
    }

    /** A redirect to the backend's own address is turned into one to the proxy. */
    private static String rewriteLocation(Route route, HttpServletRequest request, String location) {
        String base = route.targetUrl().endsWith("/")
                ? route.targetUrl().substring(0, route.targetUrl().length() - 1)
                : route.targetUrl();
        if (!location.startsWith(base)) {
            return location;
        }
        String path = location.substring(base.length());
        if (route.stripPrefix()) {
            path = route.pathPrefix().replaceAll("/$", "") + path;
        }
        String host = request.getHeader("Host");
        return request.getScheme() + "://" + (host != null ? host : request.getServerName()) + path;
    }

    private static void backendUnavailable(HttpServletRequest request, HttpServletResponse response, Route route,
            String outcome, int status, Exception e) throws IOException {
        ProxyResponses.setOutcome(request, outcome);
        LOG.error("Backend for route={} at {} failed: {} {}", route.id(), route.targetUrl(),
                e.getClass().getSimpleName(), e.getMessage() == null ? "" : e.getMessage());
        if (status == 504) {
            ProxyResponses.writeError(response, 504, "Gateway Timeout",
                    "The backend service did not respond in time.");
        } else {
            ProxyResponses.writeError(response, 502, "Bad Gateway", "The backend service is unavailable.");
        }
    }

    /** Header names listed in Connection are hop-by-hop for this message too. */
    private static Set<String> connectionTokens(java.util.Enumeration<String> values) {
        Set<String> tokens = new java.util.HashSet<>();
        while (values.hasMoreElements()) {
            for (String token : values.nextElement().split(",")) {
                tokens.add(token.trim().toLowerCase(Locale.ROOT));
            }
        }
        return tokens;
    }
}
