#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."

fail() {
  echo "release-gate.test: $1" >&2
  exit 1
}

# Every third-party container image in bin/release-gate must be digest-pinned.
for var in CURL_IMAGE PULUMI_IMAGE TOFU_IMAGE; do
  line=$(grep -E "^readonly ${var}=" bin/release-gate || true)
  [[ -n $line ]] || fail "bin/release-gate is missing readonly $var"
  [[ $line =~ @sha256:[0-9a-f]{64} ]] || fail "bin/release-gate $var is not digest-pinned: $line"
done

# Keep the OpenTofu CLI version in sync across release-gate, ./dev protocol, and smoke tests.
gate_tofu_ref=$(sed -n 's|^readonly TOFU_IMAGE=\${TOFU_IMAGE:-\([^@]*\)@sha256:[0-9a-f]\{64\}}$|\1|p' bin/release-gate)
[[ -n $gate_tofu_ref ]] || fail "could not parse TOFU_IMAGE version from bin/release-gate"
grep -F "docker pull $gate_tofu_ref" dev >/dev/null ||
  fail "dev does not pull the same OpenTofu version as bin/release-gate ($gate_tofu_ref)"
grep -F "\"$gate_tofu_ref\"" modules/pulumi-cli-smoke/src/test/java/app/statedb/pulumiclismoke/TerraformCliSmokeIT.java >/dev/null ||
  fail "TerraformCliSmokeIT.java does not default to the same OpenTofu version as bin/release-gate ($gate_tofu_ref)"

# Cleanup must remove the OpenTofu container on normal exit or failure.
cleanup_block=$(sed -n '/^cleanup() {/,/^}/p' bin/release-gate)
grep -F '"$TOFU"' <<<"$cleanup_block" >/dev/null ||
  fail "cleanup() in bin/release-gate does not remove \$TOFU"

# Exercise the exact tls_proxy implementation embedded in bin/release-gate.
work=$(mktemp -d)
upstream_pid=
proxy_pid=
cleanup() {
  [[ -z $proxy_pid ]] || kill "$proxy_pid" 2>/dev/null || true
  [[ -z $upstream_pid ]] || kill "$upstream_pid" 2>/dev/null || true
  [[ -z $proxy_pid ]] || wait "$proxy_pid" 2>/dev/null || true
  [[ -z $upstream_pid ]] || wait "$upstream_pid" 2>/dev/null || true
  rm -rf "$work"
}
trap cleanup EXIT

awk "
  /^tls_proxy\(\)/ { in_fn = 1; next }
  in_fn && /^PY$/ { exit }
  in_fn && capture { print }
  in_fn && /<<'PY'$/ { capture = 1 }
" bin/release-gate >"$work/tls-proxy.py"
[[ -s $work/tls-proxy.py ]] || fail "could not extract tls_proxy Python source from bin/release-gate"

cat >"$work/openssl.cnf" <<'EOF'
[req]
distinguished_name = dn
x509_extensions = v3_ext
prompt = no

[dn]
CN = statedb.gate.test

[v3_ext]
basicConstraints = critical, CA:TRUE
keyUsage = critical, digitalSignature, keyCertSign
extendedKeyUsage = serverAuth
subjectAltName = DNS:statedb.gate.test, IP:127.0.0.1
EOF
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 \
  -nodes -days 1 -config "$work/openssl.cnf" \
  -keyout "$work/tls-key.pem" -out "$work/tls-cert.pem" 2>/dev/null

read -r upstream_port proxy_port < <(python3 -c '
import socket
sockets = []
for _ in range(2):
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    sockets.append(s)
print(sockets[0].getsockname()[1], sockets[1].getsockname()[1])
for s in sockets:
    s.close()
')

cat >"$work/upstream.py" <<'PY'
import http.server, json, sys

port = int(sys.argv[1])

class Handler(http.server.BaseHTTPRequestHandler):
    def handle_any(self):
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length else b""
        host = self.headers.get("Host", "")
        if self.path == "/api/v2/ping":
            self.send_response(204)
            self.send_header("TFP-API-Version", "2.6")
            self.send_header("X-Observed-Host", host)
            self.end_headers()
            return
        payload = json.dumps({
            "method": self.command,
            "path": self.path,
            "host": host,
            "body": body.decode("utf-8"),
        }).encode("utf-8")
        status = 201 if self.command == "POST" else 200
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, format, *args):
        pass

    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = handle_any

http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
PY

python3 "$work/upstream.py" "$upstream_port" &
upstream_pid=$!
python3 "$work/tls-proxy.py" 127.0.0.1 "$upstream_port" 127.0.0.1 "$proxy_port" \
  "$work/tls-cert.pem" "$work/tls-key.pem" >"$work/proxy.log" 2>&1 &
proxy_pid=$!

python3 - "$proxy_port" "$work/tls-cert.pem" <<'PY'
import http.client, json, ssl, sys, time

port, cafile = int(sys.argv[1]), sys.argv[2]
ctx = ssl.create_default_context(cafile=cafile)

def tls_conn():
    return http.client.HTTPSConnection("127.0.0.1", port, context=ctx, timeout=10)

# Wait for the TLS proxy and mock upstream to accept connections.
last_err = None
for _ in range(40):
    try:
        conn = tls_conn()
        conn.request("GET", "/api/v2/ping", headers={"Host": "statedb.gate.test:8443"})
        resp = conn.getresponse()
        body = resp.read()
        conn.close()
        break
    except Exception as e:
        last_err = e
        time.sleep(0.1)
else:
    raise SystemExit(f"tls proxy never became ready: {last_err}")

assert resp.status == 204, f"expected 204, got {resp.status}"
assert body == b"", f"expected empty 204 body, got {body!r}"
assert resp.getheader("TFP-API-Version") == "2.6", f"unexpected header: {resp.getheaders()}"
assert resp.getheader("X-Observed-Host") == "statedb.gate.test:8443", (
    f"Host header was not preserved on ping: {resp.getheader('X-Observed-Host')!r}"
)

# POST with Content-Length must preserve Host and forward the body verbatim.
conn = tls_conn()
post_body = b'{"data":{"type":"state-versions"}}'
conn.request(
    "POST",
    "/tfe/api/v2/workspaces/ws-1/state-versions",
    body=post_body,
    headers={"Host": "statedb.gate.test:8443", "Content-Type": "application/vnd.api+json"},
)
resp = conn.getresponse()
data = json.loads(resp.read().decode("utf-8"))
conn.close()
assert resp.status == 201, f"expected 201, got {resp.status}"
assert data["host"] == "statedb.gate.test:8443", f"Host not preserved on POST: {data}"
assert data["body"] == post_body.decode("utf-8"), f"POST body mangled: {data}"

# Chunked PUT must decode chunks cleanly and preserve Host.
conn = tls_conn()
conn.putrequest("PUT", "/tfe/uploads/u1/tok/state", skip_host=True)
conn.putheader("Host", "statedb.gate.test:8443")
conn.putheader("Transfer-Encoding", "chunked")
conn.endheaders()
conn.send(b"5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n")
resp = conn.getresponse()
data = json.loads(resp.read().decode("utf-8"))
conn.close()
assert resp.status == 200, f"expected 200, got {resp.status}"
assert data["host"] == "statedb.gate.test:8443", f"Host not preserved on chunked PUT: {data}"
assert data["body"] == "hello world", f"chunked PUT body mangled: {data}"
PY

echo "release-gate checks passed"
