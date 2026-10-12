#!/usr/bin/env bash
set -euo pipefail

BOOTSTRAP_SERVERS="${KAFKA_BOOTSTRAP_SERVERS:-kafka:29092}"

echo "[kafka-topic-init] waiting for kafka broker: ${BOOTSTRAP_SERVERS}"
until kafka-broker-api-versions --bootstrap-server "${BOOTSTRAP_SERVERS}" >/dev/null 2>&1; do
  sleep 2
done

create_topic() {
  local topic="$1"
  local partitions="$2"
  local retention_ms="$3"

  kafka-topics --bootstrap-server "${BOOTSTRAP_SERVERS}" \
    --create --if-not-exists \
    --topic "${topic}" \
    --partitions "${partitions}" \
    --replication-factor 1 \
    --config retention.ms="${retention_ms}" \
    --config cleanup.policy=delete
}

# Retention follows layered strategy for local/dev footprint control.
create_topic "crypto-trades" 12 86400000
create_topic "crypto-trades-dwd" 12 86400000
create_topic "crypto-trades-late" 12 1209600000
create_topic "crypto-trades-dlq" 6 1209600000
create_topic "crypto-ingest-malformed" 6 1209600000
create_topic "crypto-trades-dq-quarantine" 6 259200000
create_topic "crypto-trades-dq-late" 6 1209600000
create_topic "crypto-trades-suspect" 6 259200000
create_topic "crypto-kline" 6 259200000
create_topic "crypto-kline-late" 6 1209600000
create_topic "crypto-alerts" 3 604800000
# cross-exchange arbitrage alerts (7 days retention — operational window)
create_topic "crypto-arbitrage" 3 604800000
# on-chain transfer evidence stream (14 days retention — replay/debug window)
create_topic "crypto-onchain-transfers" 6 1209600000
# : order-book depth snapshots (1 day retention — high-volume, snapshot also in Redis)
create_topic "crypto-depth" 6 86400000

echo "[kafka-topic-init] topics initialized successfully"
