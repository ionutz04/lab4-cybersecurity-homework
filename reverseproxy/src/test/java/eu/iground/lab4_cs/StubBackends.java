package eu.iground.lab4_cs;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.sun.net.httpserver.HttpServer;

/**
 * Two tiny HTTP servers standing in for backendservice1/2 during tests. Each answers with
 * a plain-text echo of what it received; /serviceN/status/CODE answers with CODE.
 */
final class StubBackends {

    static final HttpServer BACKEND1 = start("service1");
    static final HttpServer BACKEND2 = start("service2");
    /** A port with nothing listening on it: a backend that is down. */
    static final int DEAD_PORT = freePort();

    private StubBackends() {
    }

    static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static HttpServer start(String name) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getRawPath();
                int status = 200;
                if (path.startsWith("/" + name + "/status/")) {
                    status = Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
                }
                Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                headers.putAll(exchange.getRequestHeaders());
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String reply = "service=" + name
                        + "\nmethod=" + exchange.getRequestMethod()
                        + "\nuri=" + exchange.getRequestURI().getRawPath()
                        + (exchange.getRequestURI().getRawQuery() == null ? "" : "?" + exchange.getRequestURI().getRawQuery())
                        + "\nheaders=" + headers
                        + "\nbody=" + body + "\n";
                byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("X-Backend", name);
                exchange.getResponseHeaders().add("Content-Type", "text/plain");
                if (status == 204 || status == 304) {
                    exchange.sendResponseHeaders(status, -1);
                } else {
                    exchange.sendResponseHeaders(status, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
