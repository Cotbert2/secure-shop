#!/usr/bin/env bash
# Verifies that the login throttle is keyed per client behind the gateway.
# The probes run from two throw-away containers on the compose network, so each
# reaches the gateway from a different client address and the host's own login
# budget (used by the other suites) is not touched:
#   1. client A: 5 wrong logins get 401 and the 6th gets 429;
#   2. client A again, with a spoofed X-Forwarded-For: still 429 (no escape);
#   3. client B, a different address: a wrong login gets 401, not 429, so one
#      blocked client does not lock out the others.
# Run from the repo root; COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILE are
# honoured like in verify-seed.sh. Set NETWORK to name the compose network
# yourself. Wait a minute before running it twice in a row.
# Usage: scripts/verify-login-throttle.sh [gateway-url-inside-the-network]
#        (default: http://gateway:8088)
set -uo pipefail

GATEWAY_URL="${1:-http://gateway:8088}"
IMAGE="${CURL_IMAGE:-curlimages/curl:8.11.1}"
COMPOSE=(docker compose)
[ -n "${COMPOSE_ENV_FILE:-}" ] && COMPOSE+=(--env-file "$COMPOSE_ENV_FILE")

fail() { echo "FAIL: $*" >&2; exit 1; }

NETWORK="${NETWORK:-}"
if [ -z "$NETWORK" ]; then
  gateway_id="$("${COMPOSE[@]}" ps -q gateway)"
  [ -n "$gateway_id" ] || fail "the gateway container is not running"
  NETWORK="$(docker inspect --format '{{range $name, $_ := .NetworkSettings.Networks}}{{$name}} {{end}}' "$gateway_id" | cut -d' ' -f1)"
fi
[ -n "$NETWORK" ] || fail "could not determine the compose network"

# Client A stays alive while client B runs, so Docker cannot hand B the address
# A just released (it reuses the lowest free one).
client_a="$(docker run -d --network "$NETWORK" --entrypoint sleep "$IMAGE" 120)" || fail "could not start client A"
trap 'docker rm -f "$client_a" >/dev/null 2>&1' EXIT

in_client_a() { docker exec "$client_a" sh -c "$1"; }
in_client_b() { docker run --rm --network "$NETWORK" --entrypoint sh "$IMAGE" -c "$1"; }

attempt='curl -s -o /dev/null -w "%{http_code}" --max-time 15 -X POST -H "Content-Type: application/json" -d "{\"identifier\":\"nobody@example.com\",\"password\":\"wrong-password\"}"'
login_url="$GATEWAY_URL/api/v1/auth/login"

# Client A: five failed logins, then the sixth is blocked, then a spoofed header.
codes_a="$(in_client_a "for i in 1 2 3 4 5 6; do $attempt $login_url; echo -n ' '; done; $attempt -H 'X-Forwarded-For: 203.0.113.77' $login_url")" \
  || fail "client A could not reach the gateway at $GATEWAY_URL"
expected_a="401 401 401 401 401 429 429"
[ "${codes_a// /}" = "${expected_a// /}" ] || fail "client A got: $codes_a (expected $expected_a)"
echo "OK: client A got 5 x 401, then 429, and a spoofed X-Forwarded-For did not escape the block"

# Client B: a different container, therefore a different address and bucket.
code_b="$(in_client_b "$attempt $login_url")" || fail "client B could not reach the gateway"
[ "$code_b" = "401" ] || fail "client B got $code_b (expected 401: its bucket is separate from the blocked client A)"
echo "OK: client B got 401 while client A is blocked (separate login buckets)"
