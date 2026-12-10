# Forward auth at the edge: every /api/v1 route except the public ones needs a
# bearer token that the users service accepts on /api/v1/auth/me.

BAD=(-H "Authorization: Bearer bad-token")

# Protected: one representative path per prefix (plus the non-public auth paths).
PROTECTED_BACKENDS=(
  "users:/api/v1/users" "users:/api/v1/roles" "users:/api/v1/user-roles"
  "users:/api/v1/modulos" "users:/api/v1/menus" "users:/api/v1/auth/me"
  "users:/api/v1/auth/logout"
  "products:/api/v1/products" "products:/api/v1/categories"
  "products:/api/v1/product-categories"
  "orders:/api/v1/orders" "orders:/api/v1/orders/7/items"
)
for entry in "${PROTECTED_BACKENDS[@]}"; do
  stub="${entry%%:*}"; path="${entry#*:}"
  assert_blocked "$path without token -> 401" 401 GET "$path"
  assert_blocked "$path with bad token -> 401" 401 GET "$path" "${BAD[@]}"
  assert_routed "$path with valid token -> $stub" "$stub" "$path" GET "$path" "${AUTH[@]}"
done

# Public: reachable without any token.
assert_routed "POST /api/v1/auth/login is public" users /api/v1/auth/login POST /api/v1/auth/login
assert_routed "GET /api/v1/auth/google is public" users /api/v1/auth/google GET /api/v1/auth/google
assert_routed "GET /api/v1/auth/google/callback is public" users /api/v1/auth/google/callback GET /api/v1/auth/google/callback
assert_routed "POST /api/v1/auth/google/complete is public" users /api/v1/auth/google/complete POST /api/v1/auth/google/complete
assert_routed "POST /api/v1/auth/google/register is public" users /api/v1/auth/google/register POST /api/v1/auth/google/register
assert_routed "POST /api/v1/auth/email-code/verify is public" users /api/v1/auth/email-code/verify POST /api/v1/auth/email-code/verify
assert_routed "POST /api/v1/users/register is public" users /api/v1/users/register POST /api/v1/users/register
assert_routed "GET /api/v1/health is public" users /api/v1/health GET /api/v1/health
assert_health_stub "GET /api/v1/health/products is public" GET /api/v1/health/products
assert_routed "GET /api/v1/health/orders is public" orders /actuator/health GET /api/v1/health/orders

# A public path must not make its siblings public.
assert_blocked "/api/v1/users without token stays protected" 401 GET /api/v1/users
assert_blocked "/api/v1/auth/login/extra without token stays protected" 401 GET /api/v1/auth/login/extra

# Not under forward auth: /ping and the frontend.
assert_status "/ping without token -> 200" 200 GET /ping
assert_routed "/ without token -> frontend" frontend / GET /

# Only the Authorization header is sent to the auth service.
request GET /api/v1/users -H "Authorization: Bearer valid-token" -H "Cookie: session=secret" -H "X-Custom: leak" >/dev/null
sent="$(compose exec -T probe curl -s http://users:3001/__last-auth-headers | tr -d '\r')"
if printf '%s\n' "$sent" | grep -qx authorization \
   && ! printf '%s\n' "$sent" | grep -qxE 'cookie|x-custom'; then
  _ok "forward auth sends only the Authorization header (plus Traefik forwarded headers)"
else
  _fail "forward auth sends only the Authorization header" "auth service received headers: $(echo "$sent" | tr '\n' ' ')"
fi
