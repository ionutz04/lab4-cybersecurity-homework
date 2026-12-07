package eu.iground.lab4_cs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Runs the real proxy (plain HTTP here; TLS has its own test) in front of two stub backends
 * and a dead one, and checks routing, forwarding, auth, error handling and logging.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.ssl.enabled=false",
        "logging.file.name=",
        "proxy.read-timeout=2s",
        "proxy.auth.api-keys=test-key-1,test-key-2",
        "proxy.rate-limit.enabled=false",
})
@ExtendWith(OutputCaptureExtension.class)
class ReverseProxyIntegrationTest {

    @DynamicPropertySource
    static void backends(DynamicPropertyRegistry registry) {
        registry.add("proxy.routes[0].id", () -> "service1");
        registry.add("proxy.routes[0].path-prefix", () -> "/service1");
        registry.add("proxy.routes[0].target-url", () -> StubBackends.url(StubBackends.BACKEND1));
        registry.add("proxy.routes[1].id", () -> "service2");
        registry.add("proxy.routes[1].path-prefix", () -> "/service2");
        registry.add("proxy.routes[1].target-url", () -> StubBackends.url(StubBackends.BACKEND2));
        registry.add("proxy.routes[2].id", () -> "down");
        registry.add("proxy.routes[2].path-prefix", () -> "/down");
        registry.add("proxy.routes[2].target-url", () -> "http://127.0.0.1:" + StubBackends.DEAD_PORT);
        registry.add("proxy.routes[3].id", () -> "public");
        registry.add("proxy.routes[3].path-prefix", () -> "/public");
        registry.add("proxy.routes[3].target-url", () -> StubBackends.url(StubBackends.BACKEND1));
        registry.add("proxy.routes[3].strip-prefix", () -> "true");
        registry.add("proxy.routes[3].require-api-key", () -> "false");
    }

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    @Test
    void routesToBothBackendsByPath() throws Exception {
        HttpResponse<String> one = send(request("/service1/hello").header("X-API-Key", "test-key-1"));
        HttpResponse<String> two = send(request("/service2/hello").header("X-API-Key", "test-key-2"));
        assertEquals(200, one.statusCode());
        assertTrue(one.body().contains("service=service1"));
        assertTrue(one.body().contains("uri=/service1/hello"));
        assertEquals(200, two.statusCode());
        assertTrue(two.body().contains("service=service2"));
    }

    @Test
    void forwardsMethodBodyQueryAndHeadersButNotTheApiKey() throws Exception {
        HttpResponse<String> response = send(request("/service1/items?a=1&b=x%20y")
                .header("X-API-Key", "test-key-1")
                .header("X-Custom", "kept")
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"n\":42}")));
        String body = response.body();
        assertEquals(200, response.statusCode());
        assertTrue(body.contains("method=PATCH"), body);
        assertTrue(body.contains("uri=/service1/items?a=1&b=x%20y"), body);
        assertTrue(body.contains("body={\"n\":42}"), body);
        assertTrue(body.contains("X-custom=[kept]"), body);
        assertTrue(body.contains("X-forwarded-for=[127.0.0.1]"), body);
        assertTrue(body.contains("X-forwarded-proto=[http]"), body);
        assertFalse(body.toLowerCase().contains("x-api-key"), "the backend must not see the API key");
        assertFalse(body.contains("test-key-1"));
        assertEquals("service1", response.headers().firstValue("X-Backend").orElseThrow());
    }

    @Test
    void passesBackendStatusCodesThrough() throws Exception {
        assertEquals(201, send(request("/service1/status/201").header("X-API-Key", "test-key-1")).statusCode());
        assertEquals(204, send(request("/service1/status/204").header("X-API-Key", "test-key-1")).statusCode());
        assertEquals(418, send(request("/service2/status/418").header("X-API-Key", "test-key-1")).statusCode());
        assertEquals(503, send(request("/service2/status/503").header("X-API-Key", "test-key-1")).statusCode());
    }

    @Test
    void stripsPrefixOnPublicRouteWithoutKey() throws Exception {
        HttpResponse<String> response = send(request("/public/x"));
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("uri=/x"), response.body());
    }

    @Test
    void rejectsMissingAndInvalidKeys(CapturedOutput output) throws Exception {
        HttpResponse<String> missing = send(request("/service1/hello"));
        HttpResponse<String> invalid = send(request("/service1/hello").header("X-API-Key", "wrong-secret-key"));
        assertEquals(401, missing.statusCode());
        assertTrue(missing.body().contains("Missing API key"));
        assertEquals(401, invalid.statusCode());
        assertTrue(invalid.body().contains("Invalid API key"));

        assertTrue(output.getOut().contains("Rejected: AUTH_MISSING"));
        assertTrue(output.getOut().contains("Rejected: AUTH_INVALID"));
        assertTrue(output.getOut().contains("path=/service1/hello status=401"));
        assertFalse(output.getOut().contains("wrong-secret-key"), "API keys must never be logged");
        assertFalse(output.getOut().contains("test-key-1"), "API keys must never be logged");
    }

    @Test
    void unknownRouteIs404() throws Exception {
        HttpResponse<String> response = send(request("/nope").header("X-API-Key", "test-key-1"));
        assertEquals(404, response.statusCode());
        assertTrue(response.body().contains("No route"));
    }

    @Test
    void pathTraversalIsRefused() throws Exception {
        assertEquals(400, send(request("/public/%2e%2e/service2/hello")).statusCode());
        // Refused before authentication, so it is a 400 even on a protected route.
        assertEquals(400, send(request("/service1/%2e%2e/service2/hello")).statusCode());
    }

    @Test
    void unavailableBackendIs502AndProxyKeepsWorking(CapturedOutput output) throws Exception {
        HttpResponse<String> down = send(request("/down/anything").header("X-API-Key", "test-key-1"));
        assertEquals(502, down.statusCode());
        assertTrue(down.body().contains("unavailable"));
        assertTrue(output.getOut().contains("outcome=BACKEND_UNAVAILABLE"));

        // The failure did not take the proxy down.
        assertEquals(200, send(request("/service1/ok").header("X-API-Key", "test-key-1")).statusCode());
    }

    @Test
    void acceptedRequestsAreLogged(CapturedOutput output) throws Exception {
        send(request("/service2/logged?secret=should-not-appear").header("X-API-Key", "test-key-1"));
        String log = output.getOut();
        assertTrue(log.matches("(?s).*timestamp=\\S+ client=127\\.0\\.0\\.1 method=GET path=/service2/logged "
                + "status=200 durationMs=\\d+ route=service2 outcome=FORWARDED.*"), log);
        assertFalse(log.contains("should-not-appear"), "query strings are not logged");
    }
}
