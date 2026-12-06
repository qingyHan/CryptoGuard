#!/bin/sh
set -eu

: "${MYSQL_ROOT_PASSWORD:?}" "${MYSQL_DATABASE:?}" "${MYSQL_APP_PASSWORD:?}"
: "${MYSQL_MIGRATION_USER:?}" "${MYSQL_MIGRATION_PASSWORD:?}"

case "$MYSQL_DATABASE" in
    *[!A-Za-z0-9_]* ) echo '[mysql-init] Invalid database name' >&2; exit 1 ;;
esac
case "$MYSQL_MIGRATION_USER" in
    root|crypto_app|*[!A-Za-z0-9_]* ) echo '[mysql-init] Invalid schema owner' >&2; exit 1 ;;
esac
[ "${#MYSQL_MIGRATION_USER}" -le 32 ]

owner_password=$(printf '%s' "$MYSQL_MIGRATION_PASSWORD" | base64 | tr -d '\n')
app_password=$(printf '%s' "$MYSQL_APP_PASSWORD" | base64 | tr -d '\n')

MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket --user=root <<SQL
SET @owner_statement = CONCAT(
    "CREATE USER '${MYSQL_MIGRATION_USER}'@'%' IDENTIFIED BY ",
    QUOTE(CONVERT(FROM_BASE64('${owner_password}') USING utf8mb4))
);
PREPARE principal FROM @owner_statement;
EXECUTE principal;
DEALLOCATE PREPARE principal;
GRANT ALL PRIVILEGES ON \`${MYSQL_DATABASE}\`.* TO '${MYSQL_MIGRATION_USER}'@'%';

SET @app_statement = CONCAT(
    "CREATE USER 'crypto_app'@'%' IDENTIFIED BY ",
    QUOTE(CONVERT(FROM_BASE64('${app_password}') USING utf8mb4))
);
PREPARE principal FROM @app_statement;
EXECUTE principal;
DEALLOCATE PREPARE principal;
GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE ON \`${MYSQL_DATABASE}\`.* TO 'crypto_app'@'%';
SQL

MYSQL_PWD="$MYSQL_MIGRATION_PASSWORD" mysql --protocol=socket \
    --user "$MYSQL_MIGRATION_USER" --database "$MYSQL_DATABASE" < /opt/cryptoguard/schema.sql
