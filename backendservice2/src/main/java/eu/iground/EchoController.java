package eu.iground;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

/** Test endpoints: show what the backend received through the proxy. */
@RestController
@RequestMapping("/service2")
public class EchoController {

    /** Echoes the method, path, query, headers and body of any request. */
    @RequestMapping("/echo")
    public Map<String, Object> echo(HttpServletRequest request, @RequestBody(required = false) String body) {
        Map<String, Object> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            headers.put(name, request.getHeader(name));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("service", "service2");
        result.put("method", request.getMethod());
        result.put("path", request.getRequestURI());
        result.put("query", request.getQueryString());
        result.put("headers", headers);
        result.put("body", body);
        return result;
    }

    /** Answers with the given status code, to show that the proxy passes it through. */
    @RequestMapping("/status/{code}")
    public ResponseEntity<String> status(@PathVariable int code) {
        return ResponseEntity.status(code).body("service2 answered " + code + "\n");
    }
}
