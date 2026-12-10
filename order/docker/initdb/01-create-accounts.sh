#!/bin/bash
# Runs once, on the first start of an empty data directory (docker-entrypoint-initdb.d).
#
# order_migrator  full privileges on order_db only; used by Flyway and nothing else.
# order_app       DML plus EXECUTE only; used by the orders application datasource.
#
# order_app cannot alter or drop the triggers, procedures, foreign keys and CHECK constraints
# that enforce the database-layer rules. Procedures and triggers are created by order_migrator
# (SQL SECURITY DEFINER) and keep running with the definer's privileges when order_app calls them.
set -euo pipefail

: "${MYSQL_DATABASE:?MYSQL_DATABASE is required}"
: "${ORDER_APP_PASSWORD:?ORDER_APP_PASSWORD is required}"
: "${ORDER_MIGRATOR_PASSWORD:?ORDER_MIGRATOR_PASSWORD is required}"

# Escape backslashes first, then single quotes, so any password is a valid SQL string literal.
sql_literal() {
  local value=${1//\\/\\\\}
  printf "'%s'" "${value//\'/\\\'}"
}

app_pwd=$(sql_literal "${ORDER_APP_PASSWORD}")
migrator_pwd=$(sql_literal "${ORDER_MIGRATOR_PASSWORD}")

MYSQL_PWD="${MYSQL_ROOT_PASSWORD}" mysql --protocol=socket -uroot <<SQL
CREATE USER IF NOT EXISTS 'order_migrator'@'%' IDENTIFIED BY ${migrator_pwd};
CREATE USER IF NOT EXISTS 'order_app'@'%' IDENTIFIED BY ${app_pwd};

GRANT ALL PRIVILEGES ON \`${MYSQL_DATABASE}\`.* TO 'order_migrator'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE ON \`${MYSQL_DATABASE}\`.* TO 'order_app'@'%';
SQL
