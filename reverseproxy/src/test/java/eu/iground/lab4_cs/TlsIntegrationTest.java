package eu.iground.lab4_cs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Starts the proxy with the certificate from intermediate/certs/org.iground.proxy and checks
 * that a client trusting only root/ca.crt validates the chain and gets through.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "logging.file.name=",
        "proxy.auth.api-keys=test-key-1",
})
class TlsIntegrationTest {

    private static final Path ROOT_CA = Path.of("../root/ca.crt");
    private static final Path CHAIN = Path.of("../intermediate/certs/org.iground.proxy/org.iground.proxy-chain.crt");

    @BeforeAll
    static void certificatesExist() {
        Assumptions.assumeTrue(Files.exists(ROOT_CA) && Files.exists(CHAIN),
                "run pki/issue-proxy-cert.sh first");
    }

    @DynamicPropertySource
    static void backends(DynamicPropertyRegistry registry) {
        registry.add("proxy.routes[0].id", () -> "service1");
        registry.add("proxy.routes[0].path-prefix", () -> "/service1");
        registry.add("proxy.routes[0].target-url", () -> StubBackends.url(StubBackends.BACKEND1));
    }

    @LocalServerPort
    int port;

    @Test
    void clientTrustingOnlyRootCaValidatesTheChain() throws Exception {
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        try (InputStream in = Files.newInputStream(ROOT_CA)) {
            trust.setCertificateEntry("root_ca", CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, tmf.getTrustManagers(), null);

        HttpClient http = HttpClient.newBuilder().sslContext(ssl).build();
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/service1/hello"))
                        .header("X-API-Key", "test-key-1").build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        SSLSession session = response.sslSession().orElseThrow();
        X509Certificate[] chain = (X509Certificate[]) session.getPeerCertificates();
        assertEquals("CN=org.iground.proxy", chain[0].getSubjectX500Principal().getName());
        assertEquals("CN=intermediate_ca", chain[0].getIssuerX500Principal().getName());
        assertEquals("CN=intermediate_ca", chain[1].getSubjectX500Principal().getName());
        assertEquals("CN=root_ca", chain[1].getIssuerX500Principal().getName());
    }

    @Test
    void clientWithoutRootCaRefusesTheCertificate() {
        HttpClient http = HttpClient.newHttpClient(); // JDK default trust store: no root_ca in it
        assertThrows(SSLHandshakeException.class, () -> http.send(
                HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/service1/hello")).build(),
                HttpResponse.BodyHandlers.ofString()));
    }
}
