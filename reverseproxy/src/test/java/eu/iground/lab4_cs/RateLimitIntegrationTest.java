package eu.iground.lab4_cs;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.ssl.enabled=false",
        "logging.file.name=",
        "proxy.auth.api-keys=test-key-1",
        "proxy.rate-limit.capacity=5",
        "proxy.rate-limit.refill-tokens=1",
        "proxy.rate-limit.refill-period=1h",
})
@ExtendWith(OutputCaptureExtension.class)
class RateLimitIntegrationTest {

    @DynamicPropertySource
    static void backends(DynamicPropertyRegistry registry) {
        registry.add("proxy.routes[0].id", () -> "service1");
        registry.add("proxy.routes[0].path-prefix", () -> "/service1");
        registry.add("proxy.routes[0].target-url", () -> StubBackends.url(StubBackends.BACKEND1));
    }

    @LocalServerPort
    int port;

    @Test
    void burstAboveCapacityGets429WithRetryAfter(CapturedOutput output) throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/service1/x"))
                .header("X-API-Key", "test-key-1").build();

        for (int i = 0; i < 5; i++) {
            HttpResponse<String> ok = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ok.statusCode(), "request " + (i + 1) + " is within the burst");
            assertEquals(Integer.toString(4 - i), ok.headers().firstValue("X-RateLimit-Remaining").orElseThrow());
        }
        HttpResponse<String> limited = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(429, limited.statusCode());
        assertTrue(limited.headers().firstValue("Retry-After").isPresent());
        assertTrue(output.getOut().contains("Rejected: rate limit exceeded"));
        assertTrue(output.getOut().contains("status=429"));
        assertTrue(output.getOut().contains("outcome=RATE_LIMITED"));
    }
}
