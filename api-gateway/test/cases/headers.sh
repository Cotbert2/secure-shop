# Security headers on every response; CSP only on /api (a CSP that Next.js
# tolerates needs nonces or unsafe-inline, so the frontend gets none).

check_common() {
  local label="$1" method="$2" path="$3"; shift 3
  assert_header "$label: X-Content-Type-Options" X-Content-Type-Options nosniff "$method" "$path" "$@"
  assert_header "$label: X-Frame-Options" X-Frame-Options DENY "$method" "$path" "$@"
  assert_header "$label: Referrer-Policy" Referrer-Policy no-referrer "$method" "$path" "$@"
}

check_common "/api route (valid token)" GET /api/v1/users "${AUTH[@]}"
check_common "/api route (public)" GET /api/v1/health
check_common "/api 401 from forward auth" GET /api/v1/users
check_common "/ping" GET /ping
check_common "frontend /" GET /
check_common "frontend /dashboard" GET /dashboard
check_common "/ws/stock" GET /ws/stock
# Not covered: the 404 Traefik itself answers when no router matches (for
# example /internal). Entrypoint middlewares only wrap matched routers.

CSP="default-src 'none'; frame-ancestors 'none'"
assert_header "/api route has a restrictive CSP" Content-Security-Policy "$CSP" GET /api/v1/users "${AUTH[@]}"
assert_header "/api public route has a restrictive CSP" Content-Security-Policy "$CSP" GET /api/v1/health
assert_header "/api 401 has a restrictive CSP" Content-Security-Policy "$CSP" GET /api/v1/users
assert_no_header "frontend has no CSP" Content-Security-Policy GET /
assert_no_header "/ping has no CSP" Content-Security-Policy GET /ping

# The users stub answers with Server and X-Powered-By; the gateway strips both.
assert_no_header "Server header is removed" Server GET /api/v1/health
assert_no_header "X-Powered-By header is removed" X-Powered-By GET /api/v1/health
