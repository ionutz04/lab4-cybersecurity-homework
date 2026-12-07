# Lab 4: Reverse proxy with TLS termination, rate limiting and API key authentication

```
                 HTTPS :8443                         HTTP (127.0.0.1 only)
  client  ───────────────────►  reverseproxy  ───────────►  backendservice1 :8081  (/service1/**)
 (trusts root/ca.crt)          │                └───────►  backendservice2 :8082  (/service2/**)
                               │
                               ├─ 1. RequestLoggingFilter   one access-log line per request, catches anything unhandled
                               ├─ 2. RateLimitFilter        token bucket per client IP          → 429 + Retry-After
                               ├─ 3. ApiKeyAuthFilter       X-API-Key on protected routes        → 401
                               └─ 4. ProxyController        route by path prefix and forward     → 404 / 400 / 502 / 504
```

| Module | What it is |
|---|---|
| `reverseproxy/` | The proxy (Spring Boot, port 8443, HTTPS) |
| `backendservice1/`, `backendservice2/` | The two backends: a static page at `/serviceN`, plus `/serviceN/echo` and `/serviceN/status/{code}` for testing |
| `root/`, `intermediate/` | HW1 PKI: Root CA and intermediate CA |
| `pki/issue-proxy-cert.sh` | Issues the proxy's server certificate from the intermediate CA |
| `scripts/demo.sh` | Starts everything and demonstrates each requirement with `curl` |

## Run

```bash
./pki/issue-proxy-cert.sh      # once, and again whenever the certificate expires
./scripts/demo.sh              # build, start all three services, run the demonstration
```

Or start the services yourself:

```bash
./mvnw -DskipTests package
java -jar backendservice1/target/backendservice1-1.0-SNAPSHOT.jar &
java -jar backendservice2/target/backendservice2-1.0-SNAPSHOT.jar &
(cd reverseproxy && java -jar target/reverseproxy-1.0-SNAPSHOT.jar)

curl --cacert root/ca.crt -H 'X-API-Key: demo-key-alice' https://localhost:8443/service1
```

Tests: `./mvnw test` (15 tests: token bucket unit tests, plus integration tests that run the proxy against stub backends, over plain HTTP and over TLS).

## Configuration

Everything lives in [`reverseproxy/src/main/resources/application.yaml`](reverseproxy/src/main/resources/application.yaml) under `proxy.*`. Any value can be overridden with an environment variable or a `--proxy.…=` argument, without changing code.

| Setting | Default | Override with |
|---|---|---|
| Routes (`proxy.routes[]`: `id`, `path-prefix`, `target-url`, `strip-prefix`, `require-api-key`) | `/service1` → `:8081`, `/service2` → `:8082` | `BACKEND1_URL`, `BACKEND2_URL`, or `--proxy.routes[2].…` |
| API keys (`proxy.auth.api-keys`) | `demo-key-alice,demo-key-bob` | `PROXY_API_KEYS=key1,key2` |
| Header carrying the key | `X-API-Key` | `proxy.auth.header-name` |
| Rate limit: `capacity`, `refill-tokens`, `refill-period` | 10 burst, then 5 per 1s | `PROXY_RATELIMIT_CAPACITY`, `PROXY_RATELIMIT_REFILLTOKENS`, `PROXY_RATELIMIT_REFILLPERIOD`, or `--proxy.rate-limit.…` |
| Backend timeouts | connect 2s, read 10s | `proxy.connect-timeout`, `proxy.read-timeout` |
| TLS certificate and key | `intermediate/certs/org.iground.proxy/…` | `PROXY_TLS_CERT`, `PROXY_TLS_KEY` |

The defaults for the API keys are there only so the demo runs out of the box. Set `PROXY_API_KEYS` anywhere else.

## How each requirement is met

**Reverse proxy.** [`ProxyController`](reverseproxy/src/main/java/eu/iground/lab4_cs/ProxyController.java) matches the path against the routes (first match wins, on a whole-segment boundary) and forwards the request with its method, query string, body and headers. Hop-by-hop headers are dropped (RFC 9110 §7.6.1), the API key is stripped, and `X-Forwarded-For/Proto/Host/Port` are added. The backend's status code, headers and body go back to the client unchanged. Redirects to the backend's own address are rewritten to point at the proxy.

**TLS termination.** Tomcat serves HTTPS on 8443 (TLS 1.3 and 1.2) with a certificate issued from the HW1 intermediate CA (`CN=org.iground.proxy`, SAN `localhost`, `127.0.0.1`). The server sends the leaf plus the intermediate, so a client only needs `root/ca.crt`: `curl --cacert root/ca.crt …` and `openssl s_client -CAfile root/ca.crt` both report the chain as valid. The proxy talks to the backends over plain HTTP, and the backends listen only on 127.0.0.1.

**Rate limiting.** [`TokenBucketRateLimiter`](reverseproxy/src/main/java/eu/iground/lab4_cs/TokenBucketRateLimiter.java) keeps one bucket per client IP. Requests over the limit get `429 Too Many Requests` with `Retry-After`, and every response carries `X-RateLimit-Limit` / `X-RateLimit-Remaining`. The limit applies before authentication, so guessing API keys is throttled too.

**Authentication.** [`ApiKeyAuthFilter`](reverseproxy/src/main/java/eu/iground/lab4_cs/ApiKeyAuthFilter.java) requires `X-API-Key` on routes with `require-api-key: true`. A missing or wrong key gets `401` with `WWW-Authenticate`. Keys are compared as SHA-256 digests in constant time, and only the digests are kept in memory.

**Logging and errors.** One line per request, in the console and in `reverseproxy/logs/reverseproxy.log`:

```
timestamp=2026-12-07T16:34:51Z client=127.0.0.1 method=GET path=/service1 status=200 durationMs=30 route=service1 outcome=FORWARDED
timestamp=2026-12-07T16:34:51Z client=127.0.0.1 method=GET path=/service1 status=401 durationMs=0 route=service1 outcome=AUTH_INVALID
```

Rejections also get a `Rejected: …` line from the filter that refused them. Headers and query strings are never logged, so API keys can't end up in the log. Errors the proxy answers itself, all as JSON:

| Situation | Status |
|---|---|
| No route for the path | 404 |
| Path traversal (`..`, `%2e`, `%2f`) | 400 |
| Body larger than `proxy.max-request-body` (10 MB) | 413 |
| Backend down / connection refused | 502 |
| Backend too slow | 504 |
| Anything unexpected | 500 (caught by the logging filter; the proxy keeps running) |
