#!/usr/bin/env bash
set -euo pipefail

FLINK_API="${FLINK_API:-http://flink-jobmanager:8081}"
FLINK_CLI="${FLINK_CLI:-/opt/flink/bin/flink}"
FLINK_JOBMANAGER="${FLINK_JOBMANAGER:-flink-jobmanager:8081}"
FLINK_JAR_PATH="${FLINK_JAR_PATH:-/opt/flink/usrlib/crypto-flink-jobs-1.0.0-shaded.jar}"
KAFKA_BOOTSTRAP_SERVERS="${KAFKA_BOOTSTRAP_SERVERS:-kafka:29092}"
CLICKHOUSE_URL="${CLICKHOUSE_URL:-jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=Asia/Shanghai}"
CLICKHOUSE_PASSWORD="${CLICKHOUSE_PASSWORD:-123456}"
REDIS_HOST="${REDIS_HOST:-redis}"
REDIS_PORT="${REDIS_PORT:-6379}"
DEBUG_PRINT_ENABLED="${DEBUG_PRINT_ENABLED:-false}"
KAFKA_STARTING_OFFSETS="${KAFKA_STARTING_OFFSETS:-latest}"

ACTIVE_STATES_REGEX='RUNNING|RESTARTING|CREATED|INITIALIZING|DEPLOYING|RECONCILING|CANCELLING|FAILING'

log() {
  printf '[Flink Job Submitter] %s\n' "$1"
}

fetch_jobs_json() {
  curl -sf "${FLINK_API}/jobs/overview" 2>/dev/null || true
}

job_has_active_instance() {
  local job_name="$1"
  local payload
  payload="$(fetch_jobs_json)"
  if [[ -z "${payload}" ]]; then
    return 1
  fi

  echo "${payload}" | tr '{' '\n' \
    | grep -F "\"name\":\"${job_name}\"" \
    | grep -Eq "\"state\":\"(${ACTIVE_STATES_REGEX})\""
}

wait_for_jobmanager() {
  log "Waiting for Flink JobManager REST API..."
  until curl -sf "${FLINK_API}/overview" >/dev/null 2>&1; do
    sleep 5
  done
  log "JobManager REST API is ready."
}

wait_for_taskmanager() {
  log "Waiting for TaskManager registration..."
  until curl -sf "${FLINK_API}/taskmanagers" 2>/dev/null | grep -q '"id":"'; do
    sleep 5
  done
  log "TaskManager is registered."
}

submit_job_if_needed() {
  local job_name="$1"
  shift

  if job_has_active_instance "${job_name}"; then
    log "Skip submit: ${job_name} already has an active instance."
    return 0
  fi

  log "Submitting job: ${job_name}"
  "${FLINK_CLI}" run -d --jobmanager "${FLINK_JOBMANAGER}" "$@"
}

main() {
  log "Start idempotent submit workflow..."

  if [[ ! -f "${FLINK_JAR_PATH}" ]]; then
    log "ERROR: Job jar not found: ${FLINK_JAR_PATH}"
    exit 1
  fi

  wait_for_jobmanager
  wait_for_taskmanager

  submit_job_if_needed "Kline Aggregation Job" \
    --class com.crypto.flink.job.KlineAggregationJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --clickhouse.url "${CLICKHOUSE_URL}" \
    --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
    --redis.host "${REDIS_HOST}" \
    --redis.port "${REDIS_PORT}" \
    --parallelism 4 \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
    --debug.print.enabled "${DEBUG_PRINT_ENABLED}"

  submit_job_if_needed "Price Anomaly Detection Job" \
    --class com.crypto.flink.job.PriceAnomalyDetectionJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --parallelism 2 \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
    --debug.print.enabled "${DEBUG_PRINT_ENABLED}"

  submit_job_if_needed "Volume Analysis Job" \
    --class com.crypto.flink.job.VolumeAnalysisJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --parallelism 4 \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
    --debug.print.enabled "${DEBUG_PRINT_ENABLED}"

  log "Submit workflow completed."
  log "Current jobs:"
  fetch_jobs_json || true
}

main "$@"
