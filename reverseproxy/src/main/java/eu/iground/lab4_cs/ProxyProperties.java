package eu.iground.lab4_cs;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Everything under {@code proxy.*} in application.yaml. All of it can be overridden with
 * environment variables or command-line arguments, so routes, keys and limits change
 * without touching the code.
 */
@ConfigurationProperties("proxy")
public record ProxyProperties(
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("10s") Duration readTimeout,
        @DefaultValue("10MB") org.springframework.util.unit.DataSize maxRequestBody,
        @DefaultValue List<Route> routes,
        @DefaultValue Auth auth,
        @DefaultValue RateLimit rateLimit) {

    /**
     * @param id            name used in logs
     * @param pathPrefix    requests whose path is this prefix, or starts with it followed by "/"
     * @param targetUrl     backend base URL, e.g. http://127.0.0.1:8081
     * @param stripPrefix   remove pathPrefix before forwarding
     * @param requireApiKey reject requests without a valid API key
     */
    public record Route(
            String id,
            String pathPrefix,
            String targetUrl,
            @DefaultValue("false") boolean stripPrefix,
            @DefaultValue("true") boolean requireApiKey) {
    }

    public record Auth(
            @DefaultValue("X-API-Key") String headerName,
            @DefaultValue List<String> apiKeys) {
    }

    /** Token bucket parameters, applied per client IP. */
    public record RateLimit(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("10") long capacity,
            @DefaultValue("5") long refillTokens,
            @DefaultValue("1s") Duration refillPeriod) {
    }
}
