#!/bin/sh
set -eu

required_variables="MYSQL_ADMIN_PASSWORD MYSQL_MIGRATION_USER MYSQL_MIGRATION_PASSWORD MYSQL_APP_PASSWORD"
for variable_name in $required_variables; do
  eval "variable_value=\${$variable_name:-}"
  if [ -z "$variable_value" ]; then
    echo "[mysql-principal] ${variable_name} is required" >&2
    exit 1
  fi
done

mysql_host="${MYSQL_HOST:-localhost}"
mysql_port="${MYSQL_PORT:-3306}"
mysql_admin_user="${MYSQL_ADMIN_USER:-root}"
mysql_admin_password="$MYSQL_ADMIN_PASSWORD"
mysql_migration_user="$MYSQL_MIGRATION_USER"
mysql_database="${MYSQL_DATABASE:-crypto_analysis}"

for identifier_name in mysql_admin_user mysql_migration_user mysql_database; do
  eval "identifier_value=\${$identifier_name}"
  case "$identifier_value" in
    '' | *[!A-Za-z0-9_]* )
      echo "[mysql-principal] ${identifier_name} contains unsupported characters" >&2
      exit 1
      ;;
  esac
done
if [ "${#mysql_migration_user}" -gt 32 ]; then
  echo "[mysql-principal] mysql_migration_user exceeds the MySQL account-name limit" >&2
  exit 1
fi

encoded_migration_password=$(printf '%s' "$MYSQL_MIGRATION_PASSWORD" | base64 | tr -d '\n')
encoded_app_password=$(printf '%s' "$MYSQL_APP_PASSWORD" | base64 | tr -d '\n')

MYSQL_PWD="$mysql_admin_password" mysql \
  "--host=${mysql_host}" \
  "--port=${mysql_port}" \
  "--user=${mysql_admin_user}" <<SQL
SET @migration_password = CONVERT(FROM_BASE64('${encoded_migration_password}') USING utf8mb4);
SET @create_migration_user = CONCAT(
    "CREATE USER IF NOT EXISTS '${mysql_migration_user}'@'%' IDENTIFIED BY ",
    QUOTE(@migration_password)
);
PREPARE principal_statement FROM @create_migration_user;
EXECUTE principal_statement;
DEALLOCATE PREPARE principal_statement;
SET @alter_migration_user = CONCAT(
    "ALTER USER '${mysql_migration_user}'@'%' IDENTIFIED BY ",
    QUOTE(@migration_password)
);
PREPARE principal_statement FROM @alter_migration_user;
EXECUTE principal_statement;
DEALLOCATE PREPARE principal_statement;
GRANT ALL PRIVILEGES ON ${mysql_database}.* TO '${mysql_migration_user}'@'%';

SET @app_password = CONVERT(FROM_BASE64('${encoded_app_password}') USING utf8mb4);
SET @create_app_user = CONCAT(
    "CREATE USER IF NOT EXISTS 'crypto_app'@'%' IDENTIFIED BY ",
    QUOTE(@app_password)
);
PREPARE principal_statement FROM @create_app_user;
EXECUTE principal_statement;
DEALLOCATE PREPARE principal_statement;
SET @alter_app_user = CONCAT(
    "ALTER USER 'crypto_app'@'%' IDENTIFIED BY ",
    QUOTE(@app_password)
);
PREPARE principal_statement FROM @alter_app_user;
EXECUTE principal_statement;
DEALLOCATE PREPARE principal_statement;
GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE ON ${mysql_database}.* TO 'crypto_app'@'%';
SQL

echo "[mysql-principal] dedicated migration and crypto_app users reconciled"
