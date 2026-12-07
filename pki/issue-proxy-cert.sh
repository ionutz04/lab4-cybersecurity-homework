#!/usr/bin/env bash
# Issues the reverse proxy's TLS server certificate from the HW1 intermediate CA.
#
#   root/ca.crt  ->  intermediate/ca.crt  ->  intermediate/certs/<name>/<name>.crt
#
# Output (same layout as the HW1 leaf certificates):
#   intermediate/certs/<name>/<name>.pem         proxy private key (PKCS#8)
#   intermediate/certs/<name>/<name>.crt         proxy certificate
#   intermediate/certs/<name>/<name>-chain.crt   proxy cert + intermediate (what the server sends)
set -euo pipefail

cd "$(dirname "$0")/.."

NAME="${1:-org.iground.proxy}"
DAYS="${DAYS:-30}"
CA_DIR=intermediate
OUT="$CA_DIR/certs/$NAME"

mkdir -p "$OUT"
chmod 700 "$OUT"

# A leaf must not outlive its issuer.
ca_end=$(date -d "$(openssl x509 -in "$CA_DIR/ca.crt" -noout -enddate | cut -d= -f2)" +%s)
leaf_end=$(( $(date +%s) + DAYS * 86400 ))
if (( leaf_end > ca_end )); then
  DAYS=$(( (ca_end - $(date +%s)) / 86400 ))
  echo "Shortening validity to $DAYS days so it ends before the intermediate CA does."
fi

openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$OUT/$NAME.pem"
chmod 600 "$OUT/$NAME.pem"

openssl req -new -key "$OUT/$NAME.pem" -subj "/CN=$NAME" -out "$OUT/$NAME.csr"

openssl x509 -req -in "$OUT/$NAME.csr" \
  -CA "$CA_DIR/ca.crt" -CAkey "$CA_DIR/private/ca_key.pem" \
  -set_serial "0x$(openssl rand -hex 16)" -days "$DAYS" -sha256 \
  -extfile <(cat <<EOF
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid, issuer
subjectAltName = DNS:$NAME, DNS:localhost, IP:127.0.0.1
EOF
) -out "$OUT/$NAME.crt"

cat "$OUT/$NAME.crt" "$CA_DIR/ca.crt" > "$OUT/$NAME-chain.crt"
rm "$OUT/$NAME.csr"

openssl verify -CAfile root/ca.crt -untrusted "$CA_DIR/ca.crt" "$OUT/$NAME.crt"
openssl x509 -in "$OUT/$NAME.crt" -noout -subject -issuer -enddate -ext subjectAltName
