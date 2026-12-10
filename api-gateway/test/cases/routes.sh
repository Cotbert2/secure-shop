# Route assertions for the current routes.yml. Sourced by run.sh.
# Protected routes sit behind forward auth, so these assertions send AUTH, a
# valid token (see lib.sh).

for p in auth users roles modulos menus user-roles; do
  assert_routed "/api/v1/$p -> users" users "/api/v1/$p" GET "/api/v1/$p" "${AUTH[@]}"
  assert_routed "/api/v1/$p/123 -> users" users "/api/v1/$p/123" GET "/api/v1/$p/123" "${AUTH[@]}"
done
assert_routed "/api/v1/health -> users" users /api/v1/health GET /api/v1/health

for p in products categories product-categories; do
  assert_routed "/api/v1/$p -> products" products "/api/v1/$p" GET "/api/v1/$p" "${AUTH[@]}"
  assert_routed "/api/v1/$p/42 -> products" products "/api/v1/$p/42" GET "/api/v1/$p/42" "${AUTH[@]}"
done
assert_health_stub "/api/v1/health/products -> products as /health" GET /api/v1/health/products

assert_routed "/api/v1/orders -> orders" orders /api/v1/orders GET /api/v1/orders "${AUTH[@]}"
assert_routed "/api/v1/orders/7 -> orders" orders /api/v1/orders/7 GET /api/v1/orders/7 "${AUTH[@]}"

assert_routed "/ -> frontend" frontend / GET /
assert_routed "/dashboard -> frontend" frontend /dashboard GET /dashboard

assert_status "/ping answers 200" 200 GET /ping

assert_routed "/api/v1/health/orders -> orders as /actuator/health" orders /actuator/health GET /api/v1/health/orders
