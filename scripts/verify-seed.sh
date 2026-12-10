#!/usr/bin/env bash
# Verifies that a freshly started stack is usable without manual steps:
# the seeded admin can log in and the product catalog is not empty.
# Usage: scripts/verify-seed.sh [base-url]   (default: http://localhost:8088)
set -euo pipefail

BASE_URL="${1:-http://localhost:8088}"
USERNAME="${SEED_ADMIN_USER:-jperez}"
PASSWORD="${SEED_ADMIN_PASSWORD:-ClaveSegura2026!}"

fail() { echo "FAIL: $*" >&2; exit 1; }

body="$(mktemp)"
trap 'rm -f "$body"' EXIT

login_payload="$(printf '{"identifier":"%s","password":"%s"}' "$USERNAME" "$PASSWORD")"
status="$(curl --silent --show-error --max-time 15 --output "$body" --write-out '%{http_code}' \
  -X POST -H 'Content-Type: application/json' -d "$login_payload" \
  "$BASE_URL/api/v1/auth/login")"
[ "$status" = "200" ] || fail "login as $USERNAME returned HTTP $status: $(cat "$body")"

token="$(sed -n 's/.*"accessToken" *: *"\([^"]*\)".*/\1/p' "$body")"
[ -n "$token" ] || fail "login response has no accessToken: $(cat "$body")"
echo "OK: login as $USERNAME returned 200 with an accessToken"

status="$(curl --silent --show-error --max-time 15 --output "$body" --write-out '%{http_code}' \
  -H "Authorization: Bearer $token" "$BASE_URL/api/v1/products/")"
[ "$status" = "200" ] || fail "GET /api/v1/products returned HTTP $status: $(cat "$body")"

# An empty list is "[]" or an object whose items/content/data array is empty.
compact="$(tr -d ' \n\r\t' < "$body")"
case "$compact" in
  "[]"|*'"items":[]'*|*'"content":[]'*|*'"data":[]'*|"") fail "product list is empty: $compact" ;;
esac
echo "OK: GET /api/v1/products returned a non-empty list"
