#!/usr/bin/env bash
# Assertion helpers. Source this file; requires GATEWAY_URL and a `probe` service.

COMPOSE_FILE="${COMPOSE_FILE:-$(dirname "${BASH_SOURCE[0]}")/compose.yaml}"
GATEWAY_URL="${GATEWAY_URL:-http://gateway:8088}"
# Token accepted by the stub users service on /api/v1/auth/me.
AUTH=(-H "Authorization: Bearer valid-token")
PASSED=0
FAILED=0

compose() { docker compose -f "$COMPOSE_FILE" "$@"; }

# request METHOD PATH [curl args...]
# Prints the raw response (status line, headers, blank line, body) on stdout.
request() {
  local method="$1" path="$2"
  shift 2
  compose exec -T probe curl -s -i --max-time 5 -X "$method" "$@" "${GATEWAY_URL}${path}"
}

_ok() { PASSED=$((PASSED + 1)); echo "  ok   $1"; }
_fail() { FAILED=$((FAILED + 1)); echo "  FAIL $1"; echo "       $2"; }

status_of() { printf '%s' "$1" | head -n1 | awk '{print $2}'; }
header_of() { { printf '%s' "$1" | tr -d '\r' | grep -i "^$2:" || true; } | head -n1 | sed -e 's/^[^:]*: *//'; }

# assert_status DESCRIPTION EXPECTED_STATUS METHOD PATH [curl args...]
assert_status() {
  local desc="$1" expected="$2"; shift 2
  local resp; resp="$(request "$@")"
  local got; got="$(status_of "$resp")"
  if [ "$got" = "$expected" ]; then _ok "$desc"; else _fail "$desc" "expected status $expected, got '$got'"; fi
}

# assert_routed DESCRIPTION EXPECTED_STUB EXPECTED_BACKEND_PATH METHOD PATH [curl args...]
# Checks a 200, the stub name that answered, and the path the stub received.
assert_routed() {
  local desc="$1" stub="$2" bpath="$3"; shift 3
  local resp; resp="$(request "$@")"
  local got; got="$(status_of "$resp")"
  if [ "$got" != "200" ]; then _fail "$desc" "expected status 200, got '$got'"; return; fi
  if ! printf '%s' "$resp" | tr -d '\r' | grep -qx "Name: $stub"; then
    _fail "$desc" "expected stub '$stub', got '$(printf '%s' "$resp" | tr -d '\r' | grep '^Name:')'"; return
  fi
  if ! printf '%s' "$resp" | tr -d '\r' | grep -Eq "^(GET|POST|PUT|PATCH|DELETE|OPTIONS|HEAD) ${bpath} HTTP/"; then
    _fail "$desc" "expected backend path '$bpath', got '$(printf '%s' "$resp" | tr -d '\r' | grep -E '^(GET|POST|PUT|PATCH|DELETE|OPTIONS|HEAD) ' | head -n1)'"; return
  fi
  _ok "$desc"
}

# assert_health_stub DESCRIPTION METHOD PATH [curl args...]
# whoami answers /health with 200 and an empty body instead of echoing the
# request, so an empty 200 proves the request reached a stub as /health. Any
# other path would produce an echo body ("Name: ...").
assert_health_stub() {
  local desc="$1"; shift
  local resp; resp="$(request "$@")"
  local got; got="$(status_of "$resp")"
  local body; body="$(printf '%s' "$resp" | tr -d '\r' | sed '1,/^$/d')"
  if [ "$got" = "200" ] && [ -z "$body" ]; then _ok "$desc"; else _fail "$desc" "expected empty 200 from stub /health, got status '$got' body '$body'"; fi
}

# assert_blocked DESCRIPTION EXPECTED_STATUS METHOD PATH [curl args...]
# Checks the status and that no stub answered (whoami bodies carry "Name: <stub>").
assert_blocked() {
  local desc="$1" expected="$2"; shift 2
  local resp; resp="$(request "$@")"
  local got; got="$(status_of "$resp")"
  if [ "$got" != "$expected" ]; then _fail "$desc" "expected status $expected, got '$got'"; return; fi
  if printf '%s' "$resp" | tr -d '\r' | grep -q '^Name:'; then
    _fail "$desc" "request reached a stub: '$(printf '%s' "$resp" | tr -d '\r' | grep '^Name:')'"; return
  fi
  _ok "$desc"
}

# assert_header DESCRIPTION HEADER EXPECTED_VALUE METHOD PATH [curl args...]
assert_header() {
  local desc="$1" name="$2" expected="$3"; shift 3
  local resp; resp="$(request "$@")"
  local got; got="$(header_of "$resp" "$name")"
  if [ "$got" = "$expected" ]; then _ok "$desc"; else _fail "$desc" "header $name: expected '$expected', got '$got'"; fi
}

# assert_no_header DESCRIPTION HEADER METHOD PATH [curl args...]
assert_no_header() {
  local desc="$1" name="$2"; shift 2
  local resp; resp="$(request "$@")"
  local got; got="$(header_of "$resp" "$name")"
  if [ -z "$got" ]; then _ok "$desc"; else _fail "$desc" "header $name should be absent, got '$got'"; fi
}

# wait_for_gateway: poll /ping through the probe until it answers 200 and the
# users stub (which backs forward auth) answers directly.
wait_for_gateway() {
  local i
  for i in $(seq 1 30); do
    if [ "$(status_of "$(request GET /ping 2>/dev/null || true)")" = "200" ] \
       && compose exec -T probe curl -sf --max-time 2 http://users:3001/__last-auth-headers >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  echo "gateway did not become ready" >&2
  return 1
}

summary() {
  echo
  echo "assertions: $((PASSED + FAILED)), passed: $PASSED, failed: $FAILED"
  [ "$FAILED" -eq 0 ]
}
