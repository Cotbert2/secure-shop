#!/usr/bin/env bash
# Verifies the privilege split on order_db against a running stack:
#   - the runtime account (order_app) cannot change the schema or the database-layer rules,
#   - it can still call the procedures, and the triggers and foreign keys still fire for its writes,
#   - Flyway (order_migrator) applied V1..V8.
# Usage: scripts/verify-order-db-privileges.sh   (run from the repo root; honours COMPOSE_PROJECT_NAME
# and COMPOSE_FILE/--env-file through the usual docker compose environment variables)
set -uo pipefail

COMPOSE=(docker compose)
[ -n "${COMPOSE_ENV_FILE:-}" ] && COMPOSE+=(--env-file "$COMPOSE_ENV_FILE")

TEST_USER_ID="00000000-0000-4000-8000-0000000000aa"
UNKNOWN_USER_ID="00000000-0000-4000-8000-0000000000bb"
TEST_ORDER_ID="00000000-0000-4000-8000-0000000000cc"
OPERATOR_ID="00000000-0000-4000-8000-0000000000dd"

failures=0
pass() { echo "OK:   $*"; }
bad()  { echo "FAIL: $*"; failures=$((failures + 1)); }

# Runs one SQL statement inside the order-db container as order_app (or as $2 = root for fixtures).
# Falls back to MYSQL_PASSWORD so the same script can be pointed at the pre-split stack.
sql_app() {
  "${COMPOSE[@]}" exec -T order-db sh -c \
    'MYSQL_PWD="${ORDER_APP_PASSWORD:-$MYSQL_PASSWORD}" mysql --protocol=tcp -h 127.0.0.1 -u order_app -N -B "$MYSQL_DATABASE" -e "$1"' _ "$1" 2>&1
}

sql_root() {
  "${COMPOSE[@]}" exec -T order-db sh -c \
    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=tcp -h 127.0.0.1 -uroot -N -B "$MYSQL_DATABASE" -e "$1"' _ "$1" 2>&1
}

# expect_denied <label> <sql> <error-regex>
expect_denied() {
  local label=$1 stmt=$2 pattern=$3 out
  if out=$(sql_app "$stmt"); then
    bad "$label was allowed for order_app"
  elif echo "$out" | grep -Eq "$pattern"; then
    pass "$label denied for order_app"
  else
    bad "$label failed with an unexpected error: $out"
  fi
}

cleanup() {
  sql_root "DELETE FROM order_status_history WHERE order_id = '$TEST_ORDER_ID';
            DELETE FROM orders WHERE id = '$TEST_ORDER_ID';
            DELETE FROM ref_users WHERE user_id IN ('$TEST_USER_ID', '$UNKNOWN_USER_ID');" >/dev/null
}
trap cleanup EXIT

# 1. Schema-changing statements are denied (errors 1044, 1142, 1227, 1370).
DENIED='ERROR (1044|1142|1227|1370)'
expect_denied "DROP TRIGGER"   "DROP TRIGGER trg_orders_bi_validate_user"        "$DENIED"
expect_denied "ALTER TABLE"    "ALTER TABLE orders ADD COLUMN zz_probe INT"       "$DENIED"
expect_denied "DROP PROCEDURE" "DROP PROCEDURE sp_register_user_ref"              "$DENIED"
expect_denied "CREATE TABLE"   "CREATE TABLE zz_probe (id INT)"                   "$DENIED"
expect_denied "DROP FOREIGN KEY" "ALTER TABLE orders DROP FOREIGN KEY fk_orders_user" "$DENIED"
expect_denied "CREATE TRIGGER" "CREATE TRIGGER zz_probe BEFORE INSERT ON orders FOR EACH ROW SET NEW.total = 0" "$DENIED"

# 2. The procedure remains callable (SQL SECURITY DEFINER runs with the migrator's rights).
if out=$(sql_app "CALL sp_register_user_ref('$TEST_USER_ID', TRUE, TRUE)"); then
  pass "CALL sp_register_user_ref succeeded for order_app"
else
  bad "CALL sp_register_user_ref failed for order_app: $out"
fi

# 3. Foreign key: an order for an unregistered user is rejected (error 1452).
expect_denied "INSERT of an order for an unregistered user" \
  "INSERT INTO orders (id, user_id, order_status, total, version, created_at, updated_at) VALUES ('$TEST_ORDER_ID', '$UNKNOWN_USER_ID', 'PENDING', 0, 0, NOW(6), NOW(6))" \
  'ERROR 1452'

# 4. Triggers still fire for order_app writes.
if out=$(sql_app "INSERT INTO orders (id, user_id, order_status, total, version, created_at, updated_at) VALUES ('$TEST_ORDER_ID', '$TEST_USER_ID', 'PENDING', 0, 0, NOW(6), NOW(6))"); then
  pass "INSERT of an order for a registered client succeeded"
else
  bad "INSERT of an order for a registered client failed: $out"
fi
expect_denied "owner change (trg_orders_bu_validate)" \
  "UPDATE orders SET user_id = '$UNKNOWN_USER_ID' WHERE id = '$TEST_ORDER_ID'" 'cannot be changed'
expect_denied "invalid status transition (trg_orders_bu_validate)" \
  "UPDATE orders SET order_status = 'COMPLETED' WHERE id = '$TEST_ORDER_ID'" 'Invalid status transition'
expect_denied "status change by the order owner (T-18, trg_orders_bu_validate)" \
  "UPDATE orders SET order_status = 'CONFIRMED', updated_by = '$TEST_USER_ID' WHERE id = '$TEST_ORDER_ID'" 'ERROR 1644'
expect_denied "status change without an acting user (trg_orders_bu_validate)" \
  "UPDATE orders SET order_status = 'CONFIRMED' WHERE id = '$TEST_ORDER_ID'" 'ERROR 1644'
if sql_app "UPDATE orders SET order_status = 'CANCELLED', updated_by = '$OPERATOR_ID' WHERE id = '$TEST_ORDER_ID'" >/dev/null \
   && [ "$(sql_app "SELECT COUNT(*) FROM order_status_history WHERE order_id = '$TEST_ORDER_ID' AND changed_by = '$OPERATOR_ID'")" = "1" ]; then
  pass "status change by another user wrote one order_status_history row (trg_orders_au_log_status)"
else
  bad "status change did not write the history row"
fi

# 5. Flyway history shows V1..V9 applied successfully.
applied=$(sql_app "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1 AND version IN ('1','2','3','4','5','6','7','8','9')")
if [ "$applied" = "9" ]; then
  pass "flyway_schema_history shows V1..V9 applied"
else
  bad "flyway_schema_history shows $applied of 9 migrations applied"
fi

echo
if [ "$failures" -eq 0 ]; then
  echo "All order_db privilege checks passed"
else
  echo "$failures order_db privilege check(s) failed"
  exit 1
fi
