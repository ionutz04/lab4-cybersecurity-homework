#!/usr/bin/env bash
# End-to-end demonstration: builds everything, starts both backends and the proxy, and
# walks through each requirement with curl. Clients trust only root/ca.crt.
#
#   ./scripts/demo.sh
set -uo pipefail

cd "$(dirname "$0")/.."
ROOT=$(pwd)
PROXY=https://localhost:8443
CA=root/ca.crt
KEY=demo-key-alice
LOG=reverseproxy/logs/reverseproxy.log
PIDS=()

cleanup() { for p in "${PIDS[@]}"; do kill "$p" 2>/dev/null; done; wait 2>/dev/null; }
trap cleanup EXIT

step() { printf '\n\033[1;34m=== %s\033[0m\n' "$*"; }
show() { printf '\033[2m$ %s\033[0m\n' "$*"; eval "$@"; echo; }
wait_for() { for _ in $(seq 60); do curl -s -o /dev/null "$@" && return 0; sleep 0.5; done; echo "timed out: $*"; exit 1; }

step "Build"
./mvnw -q -B -DskipTests package || exit 1

[[ -f intermediate/certs/org.iground.proxy/org.iground.proxy-chain.crt ]] || ./pki/issue-proxy-cert.sh

step "Start backendservice1 (:8081), backendservice2 (:8082) and the proxy (:8443)"
rm -f "$LOG"
java -jar backendservice1/target/backendservice1-1.0-SNAPSHOT.jar >/tmp/backend1.out 2>&1 & PIDS+=($!)
java -jar backendservice2/target/backendservice2-1.0-SNAPSHOT.jar >/tmp/backend2.out 2>&1 & B2=$!; PIDS+=($B2)
(cd reverseproxy && exec java -jar target/reverseproxy-1.0-SNAPSHOT.jar) >/tmp/proxy.out 2>&1 & PIDS+=($!)
wait_for http://127.0.0.1:8081/service1
wait_for http://127.0.0.1:8082/service2
wait_for --cacert "$CA" "$PROXY/"

step "1. Routing to both backends"
show "curl -s --cacert $CA -H 'X-API-Key: $KEY' $PROXY/service1"
show "curl -s --cacert $CA -H 'X-API-Key: $KEY' $PROXY/service2"

step "2. Methods, headers, body and status codes are forwarded (the API key is not)"
show "curl -s --cacert $CA -X PUT -H 'X-API-Key: $KEY' -H 'X-Demo: hello' -H 'Content-Type: application/json' -d '{\"n\":1}' '$PROXY/service2/echo?x=1'"
show "curl -s -o /dev/null -w 'status=%{http_code}\n' --cacert $CA -H 'X-API-Key: $KEY' $PROXY/service1/status/201"
show "curl -s -o /dev/null -w 'status=%{http_code}\n' --cacert $CA -H 'X-API-Key: $KEY' $PROXY/service1/status/418"

step "3. HTTPS: the chain validates against the Root CA"
show "openssl s_client -connect localhost:8443 -servername localhost -CAfile $CA -showcerts </dev/null 2>/dev/null | grep -E '^ *[0-9] s:|^ *i:|Verify return code'"
show "curl -sv --cacert $CA -H 'X-API-Key: $KEY' $PROXY/service1 -o /dev/null 2>&1 | grep -E 'SSL connection|subject:|issuer:|SSL certificate verify'"
echo "Without the Root CA the client refuses the certificate:"
show "curl -s -o /dev/null -w 'exit=%{exitcode}\n' $PROXY/service1; true"

step "4. Missing or invalid API key -> 401"
show "curl -s -w '\n' --cacert $CA $PROXY/service1"
show "curl -s -w '\n' --cacert $CA -H 'X-API-Key: not-a-real-key' $PROXY/service1"

step "5. Errors: unknown route -> 404, path traversal -> 400"
show "curl -s -w '\n' --cacert $CA -H 'X-API-Key: $KEY' $PROXY/nothing-here"
show "curl -s -w '\n' --cacert $CA --path-as-is $PROXY/service1/%2e%2e/service2"

step "6. Backend unavailable -> 502, proxy stays up"
sleep 2.5  # the steps above used up part of the rate-limit bucket
kill "$B2"; wait "$B2" 2>/dev/null
show "curl -s -w '\n' --cacert $CA -H 'X-API-Key: $KEY' $PROXY/service2"
show "curl -s -o /dev/null -w 'service1 still: %{http_code}\n' --cacert $CA -H 'X-API-Key: $KEY' $PROXY/service1"

step "7. Rate limiting: 20 rapid requests (bucket capacity 10, refill 5/s)"
sleep 2.5  # let the bucket refill after the steps above
for i in $(seq 20); do
  curl -s -o /dev/null -w '%{http_code} ' --cacert "$CA" -H "X-API-Key: $KEY" "$PROXY/service1"
done; echo
show "curl -s -D - -o /dev/null --cacert $CA -H 'X-API-Key: $KEY' $PROXY/service1 | grep -iE '^HTTP|retry-after|x-ratelimit'"

step "8. Log ($LOG): accepted and rejected requests, no API keys"
show "grep -E 'outcome=(FORWARDED|AUTH_MISSING|AUTH_INVALID|RATE_LIMITED|NO_ROUTE|BAD_PATH|BACKEND_UNAVAILABLE)' $LOG | sed -E 's/^.*(timestamp=)/\\1/' | awk '!seen[\$0 ~ /outcome=/ ? gensub(/.*outcome=/, \"\", 1) : \$0]++'"
show "grep -cE '$KEY|not-a-real-key' $LOG | sed 's/^/lines containing an API key: /'"
