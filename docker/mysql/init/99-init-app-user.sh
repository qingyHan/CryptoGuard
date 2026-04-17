#!/bin/sh
set -eu

if [ -z "${MYSQL_APP_PASSWORD:-}" ]; then
  echo "[mysql-init] MYSQL_APP_PASSWORD is not set, skip crypto_app bootstrap"
  exit 0
fi

if [ -z "${MYSQL_ROOT_PASSWORD:-}" ]; then
  echo "[mysql-init] MYSQL_ROOT_PASSWORD is not set"
  exit 1
fi

escaped_password=$(printf "%s" "$MYSQL_APP_PASSWORD" | sed "s/'/''/g")
mysql_host="${MYSQL_HOST:-localhost}"
mysql_port="${MYSQL_PORT:-3306}"

mysql -h"${mysql_host}" -P"${mysql_port}" -uroot -p"${MYSQL_ROOT_PASSWORD}" <<SQL
CREATE USER IF NOT EXISTS 'crypto_app'@'%' IDENTIFIED BY '${escaped_password}';
ALTER USER 'crypto_app'@'%' IDENTIFIED BY '${escaped_password}';
GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE ON crypto_analysis.* TO 'crypto_app'@'%';
FLUSH PRIVILEGES;
SQL

echo "[mysql-init] crypto_app user ensured"
