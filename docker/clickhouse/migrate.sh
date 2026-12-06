#!/bin/sh
set -eu
export LC_ALL=C

database="${CLICKHOUSE_DB:?Set CLICKHOUSE_DB to the migration target}"
migrations="${1:-/migrations}"
script_dir="$(dirname -- "$0")"
record_migration="$script_dir/clickhouse-record-migration.sql"

fail() {
    printf '[clickhouse-migrator] %s\n' "$*" >&2
    exit 1
}

case "$database" in
    [0-9]*|*[!a-zA-Z0-9_]*) fail "CLICKHOUSE_DB must be an unquoted SQL identifier" ;;
esac

client_config=
case "${CLICKHOUSE_SECURE-false}" in
    true)
        client_config="$script_dir/clickhouse-migrate-client.xml"
        [ -r "$client_config" ] || fail "Missing ClickHouse client's TLS configuration"
        ;;
    false) ;;
    *) fail "CLICKHOUSE_SECURE must be true or false" ;;
esac

client() {
    if [ -n "$client_config" ]; then
        set -- --config-file "$client_config" --secure "$@"
    fi
    clickhouse-client --host "${CLICKHOUSE_HOST:-localhost}" --port "${CLICKHOUSE_PORT:-9000}" \
        --user "${CLICKHOUSE_USER:-default}" --password "${CLICKHOUSE_PASSWORD:-}" "$@"
}

query() {
    client --database "$database" "$@"
}

checksum() {
    digest=$(sha256sum < "$1") || return
    printf '%s\n' "${digest%% *}"
}

release_lock() {
    status=$?
    trap - EXIT
    trap '' HUP INT TERM
    query --query 'DROP TABLE schema_migration_lock SYNC' || exit 1
    if [ "$status" -eq 0 ]; then
        printf '[clickhouse-migrator] Schema is current in %s\n' "$database"
    fi
    exit "$status"
}

set -- "$migrations"/schema-*.sql
[ -f "$1" ] || fail "No schema migrations found in $migrations"
[ -r "$record_migration" ] || fail "Missing migration history query"

database_exists=$(client --database default --param_target="$database" \
    --query 'SELECT count() FROM system.databases WHERE name = {target:String}')
if [ "$database_exists" = 0 ]; then
    client --database default --param_target="$database" \
        --query 'CREATE DATABASE IF NOT EXISTS {target:Identifier}'
fi
query --query 'CREATE TABLE schema_migration_lock (held UInt8) ENGINE = Memory' ||
    fail "Cannot acquire migration lock in $database. Inspect the ClickHouse error and check for an active migration."
trap release_lock EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

query --query 'CREATE TABLE IF NOT EXISTS schema_migration_history
    (version String, checksum FixedString(64), applied_at DateTime DEFAULT now())
    ENGINE = MergeTree ORDER BY version'

history=$(query --query "SELECT version, checksum FROM schema_migration_history ORDER BY version FORMAT TSVRaw")
last_applied=
applied_versions=
if [ -n "$history" ]; then
    while read -r version stored_checksum; do
        schema="$migrations/$version.sql"
        [ -f "$schema" ] || fail "Applied migration is missing from the release: $version"
        [ "$(checksum "$schema")" = "$stored_checksum" ] ||
            fail "Checksum mismatch for applied migration: $version"
        applied_versions="$applied_versions $version"
        last_applied="$version"
    done <<EOF
$history
EOF
fi

for schema; do
    version="${schema##*/}"
    version="${version%.sql}"
    case "$version" in
        *[!a-zA-Z0-9_-]*) fail "Invalid migration filename: $version" ;;
    esac
    case "$applied_versions " in
        *" $version "*) continue ;;
    esac
    if [ -n "$last_applied" ] && [ "$version" \< "$last_applied" ]; then
        fail "Migration sorts before the latest applied version: $version"
    fi

    digest=$(checksum "$schema")
    printf '[clickhouse-migrator] Applying %s to %s\n' "$version" "$database"
    query --param_version="$version" --param_checksum="$digest" \
        --queries-file "$schema" "$record_migration"
done
