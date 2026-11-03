#!/usr/bin/env bash
set -euo pipefail

FLINK_API="${FLINK_API:-http://flink-jobmanager:8081}"
FLINK_CLI="${FLINK_CLI:-/opt/flink/bin/flink}"
FLINK_JOBMANAGER="${FLINK_JOBMANAGER:-flink-jobmanager:8081}"
FLINK_JAR_PATH="${FLINK_JAR_PATH:-/opt/flink/usrlib/crypto-flink-jobs-1.0.0-shaded.jar}"
KAFKA_BOOTSTRAP_SERVERS="${KAFKA_BOOTSTRAP_SERVERS:-kafka:29092}"
RAW_TRADE_TOPIC="${RAW_TRADE_TOPIC:-crypto-trades}"
DWD_TRADE_TOPIC="${DWD_TRADE_TOPIC:-crypto-trades-dwd}"
DQ_QUARANTINE_TOPIC="${DQ_QUARANTINE_TOPIC:-crypto-trades-dq-quarantine}"
KLINE_SOURCE_TOPIC="${KLINE_SOURCE_TOPIC:-${DWD_TRADE_TOPIC}}"
FEATURE_KLINE_TOPIC="${FEATURE_KLINE_TOPIC:-crypto-kline}"
FEATURE_TIMEFRAMES="${FEATURE_TIMEFRAMES:-1m}"
FEATURE_LOOKBACK_BARS="${FEATURE_LOOKBACK_BARS:-120}"
FEATURE_VERSION="${FEATURE_VERSION:-technical-1m}"
# 本地单 worker 共 8 slots：Kline 占 2，其余六个核心作业各占 1。
FEATURE_SNAPSHOT_PARALLELISM="${FEATURE_SNAPSHOT_PARALLELISM:-1}"
KLINE_AGGREGATION_PARALLELISM="${KLINE_AGGREGATION_PARALLELISM:-2}"
TRADE_INGEST_PARALLELISM="${TRADE_INGEST_PARALLELISM:-1}"
DWD_ETL_PARALLELISM="${DWD_ETL_PARALLELISM:-1}"
DQ_DIAGNOSTIC_PARALLELISM="${DQ_DIAGNOSTIC_PARALLELISM:-1}"
TRUST_SCORE_PARALLELISM="${TRUST_SCORE_PARALLELISM:-1}"
CROSS_SOURCE_VALIDATOR_PARALLELISM="${CROSS_SOURCE_VALIDATOR_PARALLELISM:-1}"
CROSS_SOURCE_SIGMA_THRESHOLD="${CROSS_SOURCE_SIGMA_THRESHOLD:-3.0}"
CROSS_SOURCE_MIN_SOURCES="${CROSS_SOURCE_MIN_SOURCES:-3}"
CROSS_SOURCE_MIN_RELATIVE_SCALE="${CROSS_SOURCE_MIN_RELATIVE_SCALE:-0.005}"
CROSS_SOURCE_DEVIATION_SIGNAL_TTL_SECONDS="${CROSS_SOURCE_DEVIATION_SIGNAL_TTL_SECONDS:-180}"
DQ_DIAGNOSE_API_URL="${DQ_DIAGNOSE_API_URL:-http://crypto-api:8080/api/internal/dq/diagnose}"
DQ_DIAGNOSE_API_TOKEN="${DQ_DIAGNOSE_API_TOKEN:-${JAVA_API_INTERNAL_TOKEN:-}}"
ARBITRAGE_SOURCE_TOPIC="${ARBITRAGE_SOURCE_TOPIC:-${DWD_TRADE_TOPIC}}"
FLINK_INCLUDE_ARBITRAGE_JOB="$(printf '%s' "${FLINK_INCLUDE_ARBITRAGE_JOB:-false}" | tr '[:upper:]' '[:lower:]')"
DEPTH_SOURCE_TOPIC="${DEPTH_SOURCE_TOPIC:-crypto-depth}"
DEPTH_LIQUIDITY_PARALLELISM="${DEPTH_LIQUIDITY_PARALLELISM:-2}"
DEPTH_BAND_RATIO="${DEPTH_BAND_RATIO:-0.01}"
DEPTH_ALERT_IMBALANCE_WARNING="${DEPTH_ALERT_IMBALANCE_WARNING:-0.65}"
DEPTH_ALERT_IMBALANCE_CRITICAL="${DEPTH_ALERT_IMBALANCE_CRITICAL:-0.85}"
DEPTH_ALERT_SPREAD_WARNING="${DEPTH_ALERT_SPREAD_WARNING:-0.003}"
DEPTH_ALERT_SPREAD_CRITICAL="${DEPTH_ALERT_SPREAD_CRITICAL:-0.01}"
DEPTH_ALERT_DROP_WARNING="${DEPTH_ALERT_DROP_WARNING:-0.50}"
DEPTH_ALERT_DROP_CRITICAL="${DEPTH_ALERT_DROP_CRITICAL:-0.75}"
DEPTH_ALERT_MIN_SAMPLES="${DEPTH_ALERT_MIN_SAMPLES:-10}"
FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB="$(printf '%s' "${FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB:-false}" | tr '[:upper:]' '[:lower:]')"
FLINK_INCLUDE_CEP_JOB="$(printf '%s' "${FLINK_INCLUDE_CEP_JOB:-false}" | tr '[:upper:]' '[:lower:]')"
CEP_RULE_FILE="${CEP_RULE_FILE:-/opt/flink/rules/active-rule.json}"
CEP_PARALLELISM="${CEP_PARALLELISM:-2}"
ARBITRAGE_PARALLELISM="${ARBITRAGE_PARALLELISM:-1}"
CLICKHOUSE_URL="${CLICKHOUSE_URL:-jdbc:clickhouse://clickhouse:8123/crypto_data?serverTimezone=UTC}"
CLICKHOUSE_PASSWORD="${CLICKHOUSE_PASSWORD:?Set CLICKHOUSE_PASSWORD in environment}"
REDIS_HOST="${REDIS_HOST:-redis}"
REDIS_PORT="${REDIS_PORT:-6379}"
DEBUG_PRINT_ENABLED="${DEBUG_PRINT_ENABLED:-false}"
LEGACY_KLINE_SINK_ENABLED="$(printf '%s' "${LEGACY_KLINE_SINK_ENABLED:-true}" | tr '[:upper:]' '[:lower:]')"
KAFKA_STARTING_OFFSETS="${KAFKA_STARTING_OFFSETS:-latest}"
FLINK_STATE_BACKEND="${FLINK_STATE_BACKEND:-hashmap}"
FLINK_CHECKPOINTS_DIR="${FLINK_CHECKPOINTS_DIR:-file:///opt/flink/checkpoints}"
FLINK_SAVEPOINTS_DIR="${FLINK_SAVEPOINTS_DIR:-file:///opt/flink/savepoints}"
FLINK_CHECKPOINT_INTERVAL_MS="${FLINK_CHECKPOINT_INTERVAL_MS:-120000}"
FLINK_CHECKPOINT_TIMEOUT_MS="${FLINK_CHECKPOINT_TIMEOUT_MS:-120000}"
FLINK_CHECKPOINT_MIN_PAUSE_MS="${FLINK_CHECKPOINT_MIN_PAUSE_MS:-60000}"
FLINK_CHECKPOINT_MAX_CONCURRENT="${FLINK_CHECKPOINT_MAX_CONCURRENT:-1}"
# 作业丢失后补提交时从该作业最近一次完成的 checkpoint 恢复（N-05）。
# 需要提交器挂载与 JobManager 相同的 checkpoint 卷；登记表记录「作业名 → 历次 JobID」。
FLINK_RESTORE_FROM_CHECKPOINT="$(printf '%s' "${FLINK_RESTORE_FROM_CHECKPOINT:-true}" | tr '[:upper:]' '[:lower:]')"
FLINK_CHECKPOINTS_LOCAL_DIR="${FLINK_CHECKPOINTS_LOCAL_DIR:-${FLINK_CHECKPOINTS_DIR#file://}}"
FLINK_JOB_REGISTRY_DIR="${FLINK_JOB_REGISTRY_DIR:-${FLINK_CHECKPOINTS_LOCAL_DIR}/.job-registry}"
FLINK_RESTORE_VERIFY_SECONDS="${FLINK_RESTORE_VERIFY_SECONDS:-120}"
FLINK_EXPECTED_CORE_JOBS="${FLINK_EXPECTED_CORE_JOBS:-7}"
FLINK_SUBMITTER_WATCH_MODE="$(printf '%s' "${FLINK_SUBMITTER_WATCH_MODE:-false}" | tr '[:upper:]' '[:lower:]')"
FLINK_SUBMITTER_WATCH_INTERVAL_SECONDS="${FLINK_SUBMITTER_WATCH_INTERVAL_SECONDS:-60}"
# 非监视模式启动时，Flink 不可用应在超时后快速失败，不能让容器无限等待。
# 慢速 CI 或远端集群可显式增大该值。
FLINK_STARTUP_TIMEOUT_SECONDS="${FLINK_STARTUP_TIMEOUT_SECONDS:-180}"

FLINK_EXPECTED_RUNNING_JOBS="${FLINK_EXPECTED_CORE_JOBS}"
if [[ "${FLINK_INCLUDE_ARBITRAGE_JOB}" == "true" ]]; then
  FLINK_EXPECTED_RUNNING_JOBS=$((FLINK_EXPECTED_RUNNING_JOBS + 1))
fi
if [[ "${FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB}" == "true" ]]; then
  FLINK_EXPECTED_RUNNING_JOBS=$((FLINK_EXPECTED_RUNNING_JOBS + 1))
fi
if [[ "${FLINK_INCLUDE_CEP_JOB}" == "true" ]]; then
  FLINK_EXPECTED_RUNNING_JOBS=$((FLINK_EXPECTED_RUNNING_JOBS + 1))
fi

ACTIVE_STATES_REGEX='RUNNING|RESTARTING|CREATED|INITIALIZING|DEPLOYING|RECONCILING|CANCELLING|FAILING'

if ! [[ "${FLINK_STARTUP_TIMEOUT_SECONDS}" =~ ^[1-9][0-9]*$ ]]; then
  printf '[Flink Job Submitter] ERROR: FLINK_STARTUP_TIMEOUT_SECONDS must be a positive integer\n' >&2
  exit 2
fi

validate_parallelism() {
  local name="$1"
  local value="$2"
  if ! [[ "${value}" =~ ^[1-9][0-9]*$ ]]; then
    printf '[Flink Job Submitter] ERROR: %s must be a positive integer\n' "${name}" >&2
    exit 2
  fi
}

validate_parallelism TRADE_INGEST_PARALLELISM "${TRADE_INGEST_PARALLELISM}"
validate_parallelism DWD_ETL_PARALLELISM "${DWD_ETL_PARALLELISM}"
validate_parallelism KLINE_AGGREGATION_PARALLELISM "${KLINE_AGGREGATION_PARALLELISM}"
validate_parallelism FEATURE_SNAPSHOT_PARALLELISM "${FEATURE_SNAPSHOT_PARALLELISM}"
validate_parallelism DQ_DIAGNOSTIC_PARALLELISM "${DQ_DIAGNOSTIC_PARALLELISM}"
validate_parallelism TRUST_SCORE_PARALLELISM "${TRUST_SCORE_PARALLELISM}"
validate_parallelism CROSS_SOURCE_VALIDATOR_PARALLELISM "${CROSS_SOURCE_VALIDATOR_PARALLELISM}"
validate_parallelism DEPTH_LIQUIDITY_PARALLELISM "${DEPTH_LIQUIDITY_PARALLELISM}"
validate_parallelism ARBITRAGE_PARALLELISM "${ARBITRAGE_PARALLELISM}"
validate_parallelism CEP_PARALLELISM "${CEP_PARALLELISM}"

log() {
  printf '[Flink Job Submitter] %s\n' "$1"
}

fetch_jobs_json() {
  curl -sf "${FLINK_API}/jobs/overview" 2>/dev/null || true
}

running_job_count() {
  fetch_jobs_json \
    | grep -o '"state":"RUNNING"' \
    | grep -c . \
    || true
}

# REST 层的作业状态在资源不足时仍可能是 RUNNING，但其任务会停留在
# SCHEDULED/DEPLOYING。只有所有任务都已离开这些中间状态，才算真正部署完成。
fully_running_job_count() {
  fetch_jobs_json \
    | sed 's/},{/}\
{/g' \
    | awk '
      /"state":"RUNNING"/ &&
      /"scheduled":0/ &&
      /"deploying":0/ &&
      /"initializing":0/ &&
      /"created":0/ &&
      /"reconciling":0/ { count++ }
      END { print count + 0 }
    '
}

active_job_records() {
  local job_name="$1"
  local payload
  payload="$(fetch_jobs_json)"
  if [[ -z "${payload}" ]]; then
    return 0
  fi

  echo "${payload}" \
    | sed 's/},{/}\
{/g' \
    | grep -F "\"name\":\"${job_name}" \
    | grep -E "\"state\":\"(${ACTIVE_STATES_REGEX})\"" \
    || true
}

active_job_ids() {
  local job_name="$1"
  active_job_records "${job_name}" \
    | sed -n 's/.*"jid":"\([^\"]*\)".*/\1/p' \
    | sed '/^$/d'
}

job_has_active_instance() {
  local job_name="$1"
  local ids
  ids="$(active_job_ids "${job_name}")"
  [[ -n "${ids}" ]]
}

dedupe_active_jobs() {
  local job_name="$1"
  local records
  records="$(active_job_records "${job_name}")"
  if [[ -z "${records}" ]]; then
    return 0
  fi

  local keep_id
  keep_id="$(echo "${records}" \
    | grep '"state":"RUNNING"' \
    | sed -n 's/.*"jid":"\([^\"]*\)".*/\1/p' \
    | head -n 1)"
  if [[ -z "${keep_id}" ]]; then
    keep_id="$(echo "${records}" \
      | sed -n 's/.*"jid":"\([^\"]*\)".*/\1/p' \
      | head -n 1)"
  fi

  local duplicate_ids
  duplicate_ids="$(echo "${records}" \
    | sed -n 's/.*"jid":"\([^\"]*\)".*/\1/p' \
    | sed '/^$/d' \
    | grep -Fvx "${keep_id}" || true)"
  if [[ -z "${duplicate_ids}" ]]; then
    return 0
  fi

  log "Detected duplicate active jobs for ${job_name}; keeping ${keep_id} and cancelling extras."
  while IFS= read -r duplicate_id; do
    [[ -z "${duplicate_id}" ]] && continue
    log "Cancelling duplicate job ${duplicate_id} for ${job_name}"
    "${FLINK_CLI}" cancel --jobmanager "${FLINK_JOBMANAGER}" "${duplicate_id}" || true
  done <<< "${duplicate_ids}"
}

wait_for_jobmanager() {
  log "Waiting for Flink JobManager REST API..."
  local deadline=$((SECONDS + FLINK_STARTUP_TIMEOUT_SECONDS))
  while ! curl -sf "${FLINK_API}/overview" >/dev/null 2>&1; do
    if (( SECONDS >= deadline )); then
      log "ERROR: JobManager REST API did not become ready within ${FLINK_STARTUP_TIMEOUT_SECONDS}s (${FLINK_API})"
      return 1
    fi
    sleep 5
  done
  log "JobManager REST API is ready."
}

wait_for_taskmanager() {
  log "Waiting for TaskManager registration..."
  local deadline=$((SECONDS + FLINK_STARTUP_TIMEOUT_SECONDS))
  while ! curl -sf "${FLINK_API}/taskmanagers" 2>/dev/null | grep -q '"id":"'; do
    if (( SECONDS >= deadline )); then
      log "ERROR: no registered TaskManager within ${FLINK_STARTUP_TIMEOUT_SECONDS}s (${FLINK_API})"
      return 1
    fi
    sleep 5
  done
  log "TaskManager is registered."
}

job_registry_file() {
  printf '%s/%s.jobs' "${FLINK_JOB_REGISTRY_DIR}" "$(printf '%s' "$1" | tr -c 'A-Za-z0-9' '_')"
}

# 该作业最近一次登记的 JobID 下编号最大、且含 _metadata（已完成）的 checkpoint 目录。
# 已证实无法恢复的 checkpoint 记在 failed-restores 中，不再重试。
latest_restorable_checkpoint() {
  local registry
  registry="$(job_registry_file "$1")"
  [[ -f "${registry}" ]] || return 0
  local jid
  jid="$(tail -n 1 "${registry}" | cut -d' ' -f1)"
  [[ -n "${jid}" && -d "${FLINK_CHECKPOINTS_LOCAL_DIR}/${jid}" ]] || return 0
  local candidate="" number=-1 dir n
  for dir in "${FLINK_CHECKPOINTS_LOCAL_DIR}/${jid}"/chk-*; do
    [[ -f "${dir}/_metadata" ]] || continue
    n="${dir##*/chk-}"
    [[ "${n}" =~ ^[0-9]+$ ]] || continue
    if (( n > number )); then
      number="${n}"
      candidate="${dir}"
    fi
  done
  [[ -n "${candidate}" ]] || return 0
  if [[ -f "${FLINK_JOB_REGISTRY_DIR}/failed-restores" ]] \
      && grep -Fxq "${candidate}" "${FLINK_JOB_REGISTRY_DIR}/failed-restores"; then
    log "WARN: ${candidate} previously failed to restore; not retrying it." >&2
    return 0
  fi
  printf '%s' "${candidate}"
}

record_submission() {
  mkdir -p "${FLINK_JOB_REGISTRY_DIR}"
  printf '%s %s\n' "$2" "${3:--}" >> "$(job_registry_file "$1")"
}

job_state() {
  curl -sf "${FLINK_API}/jobs/$1" 2>/dev/null \
    | sed -n 's/.*"state":"\([A-Z]*\)".*/\1/p' \
    | head -n 1
}

# 提交一次作业并登记 JobID；第一个参数为恢复路径（为空表示从配置的起始位移全新启动）。
run_and_record() {
  local job_name="$1" restore_path="$2"
  shift 2
  local output jid
  if [[ -n "${restore_path}" ]]; then
    output="$("${FLINK_CLI}" run -d -s "${restore_path}" --jobmanager "${FLINK_JOBMANAGER}" "$@")"
  else
    output="$("${FLINK_CLI}" run -d --jobmanager "${FLINK_JOBMANAGER}" "$@")"
  fi
  printf '%s\n' "${output}"
  jid="$(printf '%s' "${output}" | grep -oE '[0-9a-f]{32}' | tail -n 1 || true)"
  if [[ -z "${jid}" ]]; then
    log "ERROR: could not read JobID from flink run output for ${job_name}"
    return 1
  fi
  record_submission "${job_name}" "${jid}" "${restore_path}"
  printf '%s' "${jid}" > "${FLINK_JOB_REGISTRY_DIR}/.last-jid"
}

submit_job_if_needed() {
  local job_name="$1"
  shift

  dedupe_active_jobs "${job_name}"

  if job_has_active_instance "${job_name}"; then
    log "Skip submit: ${job_name} already has an active instance."
    return 0
  fi

  local restore_path=""
  if [[ "${FLINK_RESTORE_FROM_CHECKPOINT}" == "true" ]]; then
    restore_path="$(latest_restorable_checkpoint "${job_name}")"
  fi
  if [[ -z "${restore_path}" ]]; then
    log "Submitting job: ${job_name} (fresh start, kafka.starting.offsets=${KAFKA_STARTING_OFFSETS})"
    run_and_record "${job_name}" "" "$@"
    return
  fi

  log "Submitting job: ${job_name} (restoring from ${restore_path})"
  run_and_record "${job_name}" "${restore_path}" "$@"
  local jid state deadline=$((SECONDS + FLINK_RESTORE_VERIFY_SECONDS))
  jid="$(cat "${FLINK_JOB_REGISTRY_DIR}/.last-jid")"
  while (( SECONDS < deadline )); do
    state="$(job_state "${jid}")"
    case "${state}" in
      RUNNING)
        log "Restored ${job_name} from ${restore_path} (job ${jid})."
        return 0
        ;;
      FAILED|CANCELED)
        printf '%s\n' "${restore_path}" >> "${FLINK_JOB_REGISTRY_DIR}/failed-restores"
        log "ERROR: ${job_name} failed to restore from ${restore_path} (job ${jid} ${state}); starting fresh. Events between that checkpoint and now are not replayed."
        run_and_record "${job_name}" "" "$@"
        return
        ;;
    esac
    sleep 5
  done
  log "WARN: ${job_name} restore from ${restore_path} still ${state:-UNKNOWN} after ${FLINK_RESTORE_VERIFY_SECONDS}s; next watch cycle will re-check."
}

submit_all_jobs_once() {
  log "Start idempotent submit workflow..."

  if [[ ! -f "${FLINK_JAR_PATH}" ]]; then
    log "ERROR: Job jar not found: ${FLINK_JAR_PATH}"
    return 1
  fi

  wait_for_jobmanager
  wait_for_taskmanager
  log "Topic routing: raw=${RAW_TRADE_TOPIC}, dwd=${DWD_TRADE_TOPIC}, dq-quarantine=${DQ_QUARANTINE_TOPIC}, kline-source=${KLINE_SOURCE_TOPIC}, feature-kline=${FEATURE_KLINE_TOPIC}, arbitrage-source=${ARBITRAGE_SOURCE_TOPIC}, depth-source=${DEPTH_SOURCE_TOPIC}, include-arbitrage=${FLINK_INCLUDE_ARBITRAGE_JOB}, include-depth=${FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB}"
  log "Checkpoint routing: backend=${FLINK_STATE_BACKEND}, checkpoints=${FLINK_CHECKPOINTS_DIR}, savepoints=${FLINK_SAVEPOINTS_DIR}"

  # ===================================================================
  # 核心作业（必须启动）
  # ===================================================================

  # 1. K 线聚合、技术分析与智能预警组合流作业
  #    内含 RealTimeAnalyzer + EnhancedAlertEngine，已覆盖价格/量能/趋势检测
  #    输出: ClickHouse ODS/DWS/ADS + Redis + Kafka (kline/alerts)
  submit_job_if_needed "Kline Aggregation Job" \
    --class com.crypto.flink.job.KlineAggregationJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --trade.source.topic "${KLINE_SOURCE_TOPIC}" \
    --clickhouse.url "${CLICKHOUSE_URL}" \
    --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
    --redis.host "${REDIS_HOST}" \
    --redis.port "${REDIS_PORT}" \
    --parallelism "${KLINE_AGGREGATION_PARALLELISM}" \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
    --state.backend "${FLINK_STATE_BACKEND}" \
    --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
    --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
    --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
    --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
    --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
    --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}" \
    --debug.print.enabled "${DEBUG_PRINT_ENABLED}" \
    --legacy.kline.sink.enabled "${LEGACY_KLINE_SINK_ENABLED}"

  # 2. Realtime ADS feature snapshots. Consumes the Kline topic emitted by
  #    KlineAggregationJob and writes ads_feature_snapshot_1m.
  submit_job_if_needed "Feature Snapshot Job" \
    --class com.crypto.flink.job.FeatureSnapshotJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --kline.source.topic "${FEATURE_KLINE_TOPIC}" \
    --clickhouse.url "${CLICKHOUSE_URL}" \
    --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
    --parallelism "${FEATURE_SNAPSHOT_PARALLELISM}" \
    --feature.timeframes "${FEATURE_TIMEFRAMES}" \
    --feature.lookback.bars "${FEATURE_LOOKBACK_BARS}" \
    --feature.version "${FEATURE_VERSION}" \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
    --state.backend "${FLINK_STATE_BACKEND}" \
    --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
    --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
    --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
    --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
    --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
    --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}"

  # 3. 原始交易数据落盘 ODS（回测和离线分析的唯一数据来源）
  submit_job_if_needed "Trade Ingest Job" \
    --class com.crypto.flink.job.TradeIngestJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --trade.source.topic "${RAW_TRADE_TOPIC}" \
    --clickhouse.url "${CLICKHOUSE_URL}" \
    --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
    --parallelism "${TRADE_INGEST_PARALLELISM}" \
    --state.backend "${FLINK_STATE_BACKEND}" \
    --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
    --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
    --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
    --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
    --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
    --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}" \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}"

  # 4. ODS→DWD 清洗去重（数据仓库分层的关键环节）
  submit_job_if_needed "DWD ETL Job" \
    --class com.crypto.flink.job.DwdEtlJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --trade.source.topic "${RAW_TRADE_TOPIC}" \
    --trade.output.topic "${DWD_TRADE_TOPIC}" \
    --trade.quarantine.topic "${DQ_QUARANTINE_TOPIC}" \
    --clickhouse.url "${CLICKHOUSE_URL}" \
    --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
    --redis.host "${REDIS_HOST}" \
    --redis.port "${REDIS_PORT}" \
    --parallelism "${DWD_ETL_PARALLELISM}" \
    --state.backend "${FLINK_STATE_BACKEND}" \
    --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
    --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
    --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
    --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
    --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
    --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}" \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}"

  # 5. DQ 隔离事件归因与自愈建议。Consumes crypto-trades-dq-quarantine and writes ads_dq_diagnosis.
  submit_job_if_needed "Dq Diagnostic & Self-Healing Job" \
    --class com.crypto.flink.job.DqDiagnosticJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
    --diagnose.api.url "${DQ_DIAGNOSE_API_URL}" \
    --diagnose.api.token "${DQ_DIAGNOSE_API_TOKEN}" \
    --trade.quarantine.topic "${DQ_QUARANTINE_TOPIC}" \
    --clickhouse.url "${CLICKHOUSE_URL}" \
    --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
    --parallelism "${DQ_DIAGNOSTIC_PARALLELISM}" \
    --state.backend "${FLINK_STATE_BACKEND}" \
    --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
    --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
    --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
    --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
    --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
    --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}" \
    --debug.print.enabled "${DEBUG_PRINT_ENABLED}"

  # 6. Source trust score rolling aggregation. Writes cognition:trust:{source}:{symbol} to Redis.
  submit_job_if_needed "Trust Score Rolling Job" \
    --class com.crypto.flink.job.TrustScoreRollingJob \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
    --redis.host "${REDIS_HOST}" \
    --redis.port "${REDIS_PORT}" \
    --parallelism "${TRUST_SCORE_PARALLELISM}" \
    --state.backend "${FLINK_STATE_BACKEND}" \
    --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
    --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
    --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
    --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
    --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
    --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}" \
    --debug.print.enabled "${DEBUG_PRINT_ENABLED}"

  # 7. Cross-source verification. Writes suspect events to Kafka and ClickHouse evidence table.
  submit_job_if_needed "Cross Source Validator — Multi-Exchange Price Verification" \
    --class com.crypto.flink.job.CrossSourceValidator \
    "${FLINK_JAR_PATH}" \
    --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
    --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
    --trade.source.topic "${DWD_TRADE_TOPIC}" \
    --clickhouse.url "${CLICKHOUSE_URL}" \
    --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
    --redis.host "${REDIS_HOST}" \
    --redis.port "${REDIS_PORT}" \
    --deviation.sigma.threshold "${CROSS_SOURCE_SIGMA_THRESHOLD}" \
    --deviation.min.relative.scale "${CROSS_SOURCE_MIN_RELATIVE_SCALE}" \
    --deviation.signal.ttl.seconds "${CROSS_SOURCE_DEVIATION_SIGNAL_TTL_SECONDS}" \
    --min.sources.required "${CROSS_SOURCE_MIN_SOURCES}" \
    --parallelism "${CROSS_SOURCE_VALIDATOR_PARALLELISM}" \
    --state.backend "${FLINK_STATE_BACKEND}" \
    --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
    --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
    --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
    --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
    --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
    --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}"

  # ===================================================================
  # 可选作业（按需取消注释启用）
  # ===================================================================

  # 8. 盘口流动性一分钟聚合。与采集端共用根级 depth 开关，避免两套启停状态。
  if [[ "${FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB}" == "true" ]]; then
    submit_job_if_needed "Depth Liquidity Job" \
      --class com.crypto.flink.job.DepthLiquidityJob \
      "${FLINK_JAR_PATH}" \
      --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
      --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
      --depth.source.topic "${DEPTH_SOURCE_TOPIC}" \
      --depth.band.ratio "${DEPTH_BAND_RATIO}" \
      --alert.imbalance.warning "${DEPTH_ALERT_IMBALANCE_WARNING}" \
      --alert.imbalance.critical "${DEPTH_ALERT_IMBALANCE_CRITICAL}" \
      --alert.spread.warning "${DEPTH_ALERT_SPREAD_WARNING}" \
      --alert.spread.critical "${DEPTH_ALERT_SPREAD_CRITICAL}" \
      --alert.depth-drop.warning "${DEPTH_ALERT_DROP_WARNING}" \
      --alert.depth-drop.critical "${DEPTH_ALERT_DROP_CRITICAL}" \
      --alert.min.samples "${DEPTH_ALERT_MIN_SAMPLES}" \
      --clickhouse.url "${CLICKHOUSE_URL}" \
      --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
      --redis.host "${REDIS_HOST}" \
      --redis.port "${REDIS_PORT}" \
      --parallelism "${DEPTH_LIQUIDITY_PARALLELISM}" \
      --state.backend "${FLINK_STATE_BACKEND}" \
      --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
      --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
      --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
      --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
      --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
      --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}"
  else
    log "Skip optional job: Depth Liquidity Job disabled by FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB=${FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB}"
  fi

  # 9. 跨交易所套利检测（实时对比 OKX/Binance/Bybit 价差）
  #    通过单一开关控制是否进入 steady-state，避免提交脚本/门禁/监控口径分裂。
  if [[ "${FLINK_INCLUDE_ARBITRAGE_JOB}" == "true" ]]; then
    submit_job_if_needed "Cross-Exchange Arbitrage Job" \
      --class com.crypto.flink.job.CrossExchangeArbitrageJob \
      "${FLINK_JAR_PATH}" \
      --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
      --trade.source.topic "${ARBITRAGE_SOURCE_TOPIC}" \
      --clickhouse.url "${CLICKHOUSE_URL}" \
      --clickhouse.password "${CLICKHOUSE_PASSWORD}" \
      --redis.host "${REDIS_HOST}" \
      --redis.port "${REDIS_PORT}" \
      --arbitrage.spread.threshold 0.003 \
      --arbitrage.min.duration.ms 5000 \
      --parallelism "${ARBITRAGE_PARALLELISM}" \
      --state.backend "${FLINK_STATE_BACKEND}" \
      --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
      --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
      --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
      --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
      --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
      --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}" \
      --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
      --debug.print.enabled "${DEBUG_PRINT_ENABLED}"
  else
    log "Skip optional job: Cross-Exchange Arbitrage Job disabled by FLINK_INCLUDE_ARBITRAGE_JOB=${FLINK_INCLUDE_ARBITRAGE_JOB}"
  fi

  # 10. 受版本控制的真实 Flink CEP NFA 作业。规则变更走 savepoint + 重提交，不做伪热更新。
  if [[ "${FLINK_INCLUDE_CEP_JOB}" == "true" ]]; then
    if [[ ! -r "${CEP_RULE_FILE}" ]]; then
      log "CEP rule file is not readable: ${CEP_RULE_FILE}"
      return 1
    fi
    submit_job_if_needed "CEP Rule Runtime" \
      --class com.crypto.flink.job.CepRuleRuntimeJob \
      "${FLINK_JAR_PATH}" \
      --kafka.bootstrap.servers "${KAFKA_BOOTSTRAP_SERVERS}" \
      --kafka.starting.offsets "${KAFKA_STARTING_OFFSETS}" \
      --kline.source.topic "${FEATURE_KLINE_TOPIC}" \
      --cep.rule.file "${CEP_RULE_FILE}" \
      --redis.host "${REDIS_HOST}" \
      --redis.port "${REDIS_PORT}" \
      --parallelism "${CEP_PARALLELISM}" \
      --state.backend "${FLINK_STATE_BACKEND}" \
      --state.checkpoints.dir "${FLINK_CHECKPOINTS_DIR}" \
      --state.savepoints.dir "${FLINK_SAVEPOINTS_DIR}" \
      --checkpoint.interval "${FLINK_CHECKPOINT_INTERVAL_MS}" \
      --checkpoint.timeout "${FLINK_CHECKPOINT_TIMEOUT_MS}" \
      --checkpoint.min-pause "${FLINK_CHECKPOINT_MIN_PAUSE_MS}" \
      --checkpoint.max-concurrent "${FLINK_CHECKPOINT_MAX_CONCURRENT}"
  else
    log "Skip optional job: CEP Rule Runtime disabled by FLINK_INCLUDE_CEP_JOB=${FLINK_INCLUDE_CEP_JOB}"
  fi

  # ===================================================================
  # 已停用作业（勿取消注释，功能已被核心作业覆盖或非必要）
  # ===================================================================

  # ❌ HistoryBackfillJob        — 一次性历史回填，按有界时间窗手动执行

  log "Submit workflow completed. (${FLINK_EXPECTED_CORE_JOBS} core jobs + depth=${FLINK_INCLUDE_DEPTH_LIQUIDITY_JOB} + arbitrage=${FLINK_INCLUDE_ARBITRAGE_JOB} + cep=${FLINK_INCLUDE_CEP_JOB})"
  log "Current jobs:"
  fetch_jobs_json || true
}

main() {
  if [[ "${FLINK_SUBMITTER_WATCH_MODE}" == "true" ]]; then
    log "Watch mode enabled: interval=${FLINK_SUBMITTER_WATCH_INTERVAL_SECONDS}s, expectedRunningJobs=${FLINK_EXPECTED_RUNNING_JOBS}"
    while true; do
      if ! submit_all_jobs_once; then
        log "Submit workflow failed; will retry after ${FLINK_SUBMITTER_WATCH_INTERVAL_SECONDS}s."
      fi

      local running fully_running
      running="$(running_job_count)"
      running="${running:-0}"
      fully_running="$(fully_running_job_count)"
      fully_running="${fully_running:-0}"
      if [[ "${fully_running}" -lt "${FLINK_EXPECTED_RUNNING_JOBS}" ]]; then
        log "Fully deployed jobs below expected after submit: ${fully_running}/${FLINK_EXPECTED_RUNNING_JOBS} (RUNNING states=${running}); retry scheduled."
      else
        log "Fully deployed jobs healthy: ${fully_running}/${FLINK_EXPECTED_RUNNING_JOBS}."
      fi
      sleep "${FLINK_SUBMITTER_WATCH_INTERVAL_SECONDS}"
    done
  fi

  submit_all_jobs_once
}

# 允许测试 source 本脚本复用函数而不执行提交流程。
if [[ "${BASH_SOURCE[0]}" == "${0}" ]]; then
  main "$@"
fi
