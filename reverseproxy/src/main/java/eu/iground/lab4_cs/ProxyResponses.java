package eu.iground.lab4_cs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Error responses written by the proxy itself, plus the request attributes the access log reads. */
final class ProxyResponses {

    /** Request attribute: why the request ended the way it did (FORWARDED, AUTH_MISSING, ...). */
    static final String OUTCOME = "proxy.outcome";
    /** Request attribute: id of the matched route. */
    static final String ROUTE = "proxy.route";

    private ProxyResponses() {
    }

    static void setOutcome(HttpServletRequest request, String outcome) {
        request.setAttribute(OUTCOME, outcome);
    }

    /** Writes {"status":..,"error":..,"message":..}. The message is always proxy-authored text. */
    static void writeError(HttpServletResponse response, int status, String error, String message)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"status\":" + status
                + ",\"error\":\"" + json(error)
                + "\",\"message\":\"" + json(message) + "\"}");
    }

    private static String json(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
