#!/bin/sh
set -eu

clickhouse-client --host 127.0.0.1 \
    --user "${CLICKHOUSE_USER:-default}" --password "${CLICKHOUSE_PASSWORD:?}" \
    --database "${CLICKHOUSE_DB:?}" --multiquery < /opt/cryptoguard/schema.sql
