# Request bodies on /api routes are capped at 1 MiB (1048576 bytes).

# post_bytes BYTES PATH [curl args...] -> raw response of a POST with a body of BYTES bytes.
post_bytes() {
  local bytes="$1" path="$2"; shift 2
  compose exec -T probe sh -c "head -c $bytes /dev/zero | curl -s -i --max-time 10 -X POST -H 'Content-Type: application/octet-stream' -H 'Expect:' $* --data-binary @- ${GATEWAY_URL}${path}"
}

# assert_post_status DESCRIPTION EXPECTED BYTES PATH [curl args...]
assert_post_status() {
  local desc="$1" expected="$2"; shift 2
  local got; got="$(status_of "$(post_bytes "$@")")"
  if [ "$got" = "$expected" ]; then _ok "$desc"; else _fail "$desc" "expected status $expected, got '$got'"; fi
}

TOKEN_ARG="-H 'Authorization: Bearer valid-token'"

assert_post_status "2 MiB body to /api/v1/orders -> 413" 413 2097152 /api/v1/orders "$TOKEN_ARG"
assert_post_status "2 MiB body to /api/v1/products -> 413" 413 2097152 /api/v1/products "$TOKEN_ARG"
assert_post_status "2 MiB body to public /api/v1/auth/login -> 413" 413 2097152 /api/v1/auth/login
assert_post_status "1 MiB + 1 byte body -> 413" 413 1048577 /api/v1/orders "$TOKEN_ARG"
assert_post_status "exactly 1 MiB body passes" 200 1048576 /api/v1/orders "$TOKEN_ARG"
assert_post_status "small body to /api/v1/orders passes" 200 100 /api/v1/orders "$TOKEN_ARG"
assert_post_status "small body to public /api/v1/auth/login passes" 200 100 /api/v1/auth/login

# The frontend is not capped.
assert_post_status "2 MiB body to the frontend passes" 200 2097152 /
