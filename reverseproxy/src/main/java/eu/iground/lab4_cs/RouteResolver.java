package eu.iground.lab4_cs;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.stereotype.Component;

import eu.iground.lab4_cs.ProxyProperties.Route;

/** Maps a request path to a configured route. Validates the routing rules at startup. */
@Component
public class RouteResolver {

    private final List<Route> routes;

    public RouteResolver(ProxyProperties properties) {
        this.routes = List.copyOf(properties.routes());
        for (Route route : routes) {
            validate(route);
        }
    }

    public Optional<Route> resolve(String rawPath) {
        for (Route route : routes) {
            String prefix = trimTrailingSlash(route.pathPrefix());
            if (prefix.isEmpty() || rawPath.equals(prefix) || rawPath.startsWith(prefix + "/")) {
                return Optional.of(route);
            }
        }
        return Optional.empty();
    }

    /**
     * True if the raw (still encoded) path tries to escape its route, e.g.
     * {@code /service1/../service2} or {@code /service1/%2e%2e/x}. Such paths are refused
     * instead of being matched against one route and resolved to another by the backend.
     */
    public static boolean isSuspiciousPath(String rawPath) {
        String lower = rawPath.toLowerCase(Locale.ROOT);
        if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c") || lower.contains("\\")) {
            return true;
        }
        for (String segment : rawPath.split("/", -1)) {
            if (segment.equals("..") || segment.equals(".")) {
                return true;
            }
        }
        return false;
    }

    /** The path to send to the backend for this route. */
    public static String backendPath(Route route, String rawPath) {
        if (!route.stripPrefix()) {
            return rawPath;
        }
        String rest = rawPath.substring(trimTrailingSlash(route.pathPrefix()).length());
        return rest.isEmpty() ? "/" : rest;
    }

    private static String trimTrailingSlash(String prefix) {
        return prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
    }

    private static void validate(Route route) {
        if (route.id() == null || route.id().isBlank()) {
            throw new IllegalStateException("proxy.routes: every route needs an id");
        }
        if (route.pathPrefix() == null || !route.pathPrefix().startsWith("/")) {
            throw new IllegalStateException("proxy.routes[" + route.id() + "].path-prefix must start with '/'");
        }
        URI uri;
        try {
            uri = URI.create(route.targetUrl());
        } catch (RuntimeException e) {
            throw new IllegalStateException("proxy.routes[" + route.id() + "].target-url is not a valid URL", e);
        }
        if (uri.getHost() == null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
            throw new IllegalStateException("proxy.routes[" + route.id() + "].target-url must be an http(s) URL");
        }
    }
}
