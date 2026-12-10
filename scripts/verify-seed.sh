#!/usr/bin/env bash
# Verifies that a freshly started stack is usable without manual steps:
# the seeded admin can log in, the product catalog is not empty, and the sample
# orders are coherent across the three databases (owners exist in users_db,
# products and prices match product_db, stock movements and status history
# were written by the real services). The database checks use `docker compose
# exec`, so run them from the repo root; COMPOSE_PROJECT_NAME and
# COMPOSE_ENV_FILE are honoured like in verify-order-db-privileges.sh.
# Set SKIP_ORDERS_CHECK=1 for a stack started with ORDERS_ENABLE_SEED=false.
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

[ "${SKIP_ORDERS_CHECK:-0}" = "1" ] && { echo "SKIP: orders seed checks disabled"; exit 0; }

# ---------------------------------------------------------------- sample orders

COMPOSE=(docker compose)
[ -n "${COMPOSE_ENV_FILE:-}" ] && COMPOSE+=(--env-file "$COMPOSE_ENV_FILE")

sql_users() {
  "${COMPOSE[@]}" exec -T users-db sh -c \
    'PGPASSWORD="$POSTGRES_PASSWORD" psql -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F "|" -c "$1"' _ "$1"
}
sql_products() {
  "${COMPOSE[@]}" exec -T product-db sh -c \
    'PGPASSWORD="$POSTGRES_PASSWORD" psql -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F "|" -c "$1"' _ "$1"
}
sql_orders() {
  "${COMPOSE[@]}" exec -T order-db sh -c \
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=tcp -h 127.0.0.1 -uroot -N -B "$MYSQL_DATABASE" -e "$1"' _ "$1"
}
# Turns a list of ids (one per line) into 'a','b','c' for an SQL IN (...) clause.
sql_list() { awk 'NF { printf "%s'"'"'%s'"'"'", (n++ ? "," : ""), $1 }'; }

users="$(sql_users "SELECT username, id FROM users WHERE username IN ('cvega','mgomez','amendoza')")" \
  || fail "could not read users_db"
user_id() { printf '%s\n' "$users" | awk -F'|' -v u="$1" '$1 == u { print $2 }'; }
cvega_id="$(user_id cvega)"; mgomez_id="$(user_id mgomez)"; amendoza_id="$(user_id amendoza)"
[ -n "$cvega_id" ] && [ -n "$mgomez_id" ] && [ -n "$amendoza_id" ] || fail "seeded users cvega, mgomez and amendoza not found in users_db"
echo "OK: seeded users resolved in users_db"

# Orders owned by the seeded clients; every owner id must be a seeded user id.
orders="$(sql_orders "SELECT id, user_id, order_status FROM orders WHERE deleted_at IS NULL AND user_id IN ('$cvega_id','$mgomez_id')")" \
  || fail "could not read order_db"
[ -n "$orders" ] || fail "no sample orders found for cvega or mgomez (was the orders seed skipped?)"
order_count="$(printf '%s\n' "$orders" | wc -l | tr -d ' ')"
[ "$order_count" -ge 2 ] || fail "expected at least 2 sample orders, found $order_count"
for owner in "$cvega_id" "$mgomez_id"; do
  printf '%s\n' "$orders" | awk -F'\t' -v o="$owner" '$2 == o { found = 1 } END { exit !found }' \
    || fail "seeded client $owner owns no sample order"
done
echo "OK: $order_count sample orders exist and every owner id matches a seeded user id in users_db"

order_ids="$(printf '%s\n' "$orders" | cut -f1 | sql_list)"
items="$(sql_orders "SELECT order_id, product_id, unit_price, quantity FROM order_items WHERE order_id IN ($order_ids)")" \
  || fail "could not read order items"
[ -n "$items" ] || fail "sample orders have no items"

# Every product exists in product_db and every unit price equals the catalog price.
product_ids="$(printf '%s\n' "$items" | cut -f2 | sort -u | sql_list)"
catalog="$(sql_products "SELECT id, precio_venta, stock FROM products WHERE id IN ($product_ids)")" \
  || fail "could not read product_db"
missing="$(printf '%s\n' "$items" | cut -f2 | sort -u | while read -r pid; do
  printf '%s\n' "$catalog" | grep -q "^$pid|" || echo "$pid"; done)"
[ -z "$missing" ] || fail "order items reference products missing from product_db: $missing"
echo "OK: every order item references an existing product in product_db"

mismatch="$(printf '%s\n' "$items" | while IFS=$'\t' read -r _ pid price _; do
  catalog_price="$(printf '%s\n' "$catalog" | awk -F'|' -v p="$pid" '$1 == p { print $2 }')"
  [ "$catalog_price" = "$price" ] || echo "$pid order=$price catalog=$catalog_price"; done)"
[ -z "$mismatch" ] || fail "unit price differs from the catalog price: $mismatch"
echo "OK: every unit price equals the catalog price"

# Stock movements: one set of rows per seeded order. The net delta per order and
# product is -quantity for a live reservation and 0 for a cancelled order.
movements="$(sql_products "SELECT order_id, product_id, SUM(delta) FROM stock_movements WHERE order_id IN ($order_ids) GROUP BY order_id, product_id")" \
  || fail "could not read stock_movements"
[ -n "$movements" ] || fail "no stock_movements rows for the sample orders"
bad_delta="$(printf '%s\n' "$items" | while IFS=$'\t' read -r oid pid _ qty; do
  status="$(printf '%s\n' "$orders" | awk -F'\t' -v o="$oid" '$1 == o { print $3 }')"
  [ "$status" = "CANCELLED" ] && expected=0 || expected=$(( -qty ))
  net="$(printf '%s\n' "$movements" | awk -F'|' -v o="$oid" -v p="$pid" '$1 == o && $2 == p { print $3 }')"
  [ "$net" = "$expected" ] || echo "order=$oid product=$pid status=$status net=${net:-none} expected=$expected"; done)"
[ -z "$bad_delta" ] || fail "stock movements do not match the orders: $bad_delta"
echo "OK: stock_movements rows exist for the sample orders and their net deltas match the item quantities"

# The stock held in products is the one recorded by the latest movement.
stale="$(printf '%s\n' "$catalog" | while IFS='|' read -r pid _ stock; do
  last="$(sql_products "SELECT stock_after FROM stock_movements WHERE product_id = '$pid' ORDER BY id DESC LIMIT 1")"
  [ "$last" = "$stock" ] || echo "product=$pid stock=$stock last_movement=${last:-none}"; done)"
[ -z "$stale" ] || fail "product stock does not reflect the latest stock movement: $stale"
echo "OK: product stock reflects the stock movements"

# Status history written by the operator account (changed_by = amendoza).
operator_rows="$(sql_orders "SELECT COUNT(*) FROM order_status_history WHERE order_id IN ($order_ids) AND changed_by = '$amendoza_id'")" \
  || fail "could not read order_status_history"
[ "${operator_rows:-0}" -ge 1 ] || fail "no status history row written by amendoza for the sample orders"
echo "OK: $operator_rows status history rows were written by amendoza"

# Re-running the orders seed must be a no-op.
if "${COMPOSE[@]}" config --services | grep -qx orders-seed; then
  "${COMPOSE[@]}" run --rm --no-deps orders-seed node /seed/seed-orders.mjs >/dev/null || fail "second run of orders-seed failed"
  after="$(sql_orders "SELECT COUNT(*) FROM orders WHERE deleted_at IS NULL AND user_id IN ('$cvega_id','$mgomez_id')")"
  [ "$after" = "$order_count" ] || fail "orders-seed is not idempotent: $order_count orders before, $after after a second run"
  echo "OK: running orders-seed a second time left the order count at $after"
else
  fail "service orders-seed is not defined in compose.yaml"
fi
