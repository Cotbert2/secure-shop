# Internal service paths must never be routed (contract 2).

for path in /internal /internal/ /internal/v1/products?ids=x /internal/v1/users/x /internal/v1/stock/reservations/x; do
  assert_blocked "$path is not exposed" 404 GET "$path"
done
assert_blocked "PUT /internal/v1/stock/reservations/x is not exposed" 404 PUT /internal/v1/stock/reservations/x
assert_routed "/internals still falls to the frontend" frontend /internals GET /internals
