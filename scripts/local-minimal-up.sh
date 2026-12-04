#!/usr/bin/env bash
# 推荐通过 scripts/start-local.sh（Windows 使用 scripts/Start-LocalProject.ps1）调用本脚本。
# 本文件保留完整编排实现，供高级场景直接选择 frontend/check/ps/logs/down 等模式。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

MODE="${1:-up}"

FRONTEND_MODE="${FRONTEND_MODE:-npm}"
# Vite 的开发代理可访问 API 直连地址，仅供本机使用。
FRONTEND_HOST="127.0.0.1"
FRONTEND_NPM_PORT="${FRONTEND_NPM_PORT:-5173}"
FRONTEND_NPM_PID_FILE="${FRONTEND_NPM_PID_FILE:-${ROOT_DIR}/tmp/frontend-vite.pid}"
FRONTEND_NPM_LOG_FILE="${FRONTEND_NPM_LOG_FILE:-${ROOT_DIR}/tmp/frontend-vite.log}"

if [[ "${FRONTEND_MODE}" == "npm" ]]; then
  FRONTEND_URL="${FRONTEND_URL:-http://127.0.0.1:${FRONTEND_NPM_PORT}}"
  FRONTEND_HEALTH_URL="${FRONTEND_HEALTH_URL:-${FRONTEND_URL}/}"
else
  FRONTEND_URL="${FRONTEND_URL:-http://127.0.0.1:38000}"
  FRONTEND_HEALTH_URL="${FRONTEND_HEALTH_URL:-${FRONTEND_URL}/health}"
fi
API_HEALTH_URL="${API_HEALTH_URL:-http://127.0.0.1:18080/actuator/health}"
API_LOGIN_URL="${API_LOGIN_URL:-${FRONTEND_URL}/api/auth/login}"
PYTHON_HEALTH_URL="${PYTHON_HEALTH_URL:-http://127.0.0.1:18090/health}"
FLINK_UI_URL="${FLINK_UI_URL:-http://127.0.0.1:18081}"
CLICKHOUSE_HEALTH_URL="${CLICKHOUSE_HEALTH_URL:-http://127.0.0.1:18123/ping}"
READY_TIMEOUT_SECONDS="${READY_TIMEOUT_SECONDS:-240}"

INFRA_SERVICES=(
  kafka
  mysql
  postgres
  clickhouse
  redis
)

INIT_SERVICES=(
  kafka-topic-init
  mysql-migrator
  clickhouse-migrator
)

APP_SERVICES=(
  flink-jobmanager
  flink-taskmanager
  crypto-api
  crypto-cognition-py
  crypto-collector
)

if [[ "${FRONTEND_MODE}" == "docker" ]]; then
  APP_SERVICES+=(crypto-frontend)
fi

CORE_SERVICES=(
  "${INFRA_SERVICES[@]}"
  "${INIT_SERVICES[@]}"
  "${APP_SERVICES[@]}"
)

OPTIONAL_HEAVY_SERVICES=(
  prometheus
  grafana
  flink-taskmanager-2
)

log() {
  printf '\033[1;34m[local-minimal]\033[0m %s\n' "$*"
}

warn() {
  printf '\033[1;33m[local-minimal][warn]\033[0m %s\n' "$*"
}

die() {
  printf '\033[1;31m[local-minimal][error]\033[0m %s\n' "$*" >&2
  exit 1
}

validate_frontend_mode() {
  case "${FRONTEND_MODE}" in
    npm|docker)
      ;;
    *)
      die "FRONTEND_MODE 只能是 npm 或 docker，当前值：${FRONTEND_MODE}"
      ;;
  esac
}

compose_cmd() {
  if command -v podman >/dev/null 2>&1 && podman compose version >/dev/null 2>&1; then
    printf 'podman compose'
    return 0
  fi
  if command -v podman-compose >/dev/null 2>&1; then
    printf 'podman-compose'
    return 0
  fi
  if command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1; then
    printf 'docker compose'
    return 0
  fi
  die "找不到 podman compose / podman-compose / docker compose。请先安装 Podman Desktop 或 Docker Desktop。"
}

container_runtime_cmd() {
  if command -v podman >/dev/null 2>&1 && podman info >/dev/null 2>&1; then
    printf 'podman'
    return 0
  fi
  if command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1; then
    printf 'docker'
    return 0
  fi
  die "找不到可用容器运行时。请先启动 Podman Desktop 或 Docker Desktop。"
}

compose() {
  local cmd
  cmd="$(compose_cmd)"
  # shellcheck disable=SC2086
  ${cmd} "$@"
}

runtime() {
  local cmd
  cmd="$(container_runtime_cmd)"
  "${cmd}" "$@"
}

ensure_container_runtime() {
  if command -v podman >/dev/null 2>&1; then
    if podman machine list >/dev/null 2>&1; then
      if ! podman info >/dev/null 2>&1; then
        log "Podman machine 未运行，尝试启动..."
        podman machine start || die "Podman machine 启动失败。"
      fi
    fi
  fi
}

random_secret() {
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -hex 24
  else
    date +%s | shasum | awk '{print $1}'
  fi
}

env_get() {
  local key="$1"
  if [[ ! -f .env ]]; then
    return 1
  fi
  awk -F= -v k="${key}" '
    $0 !~ /^[[:space:]]*#/ && $1 == k {
      sub(/^[^=]*=/, "", $0)
      print $0
      found=1
      exit
    }
    END { if (!found) exit 1 }
  ' .env
}

env_key_exists() {
  local key="$1"
  [[ -f .env ]] || return 1
  awk -F= -v k="${key}" '
    $0 !~ /^[[:space:]]*#/ && $1 == k { found=1; exit }
    END { if (!found) exit 1 }
  ' .env
}

env_has_value() {
  local key="$1"
  local value
  value="$(env_get "${key}" 2>/dev/null || true)"
  [[ -n "${value}" ]]
}

replace_env_value() {
  local key="$1"
  local value="$2"
  local tmp_file
  tmp_file="$(mktemp)"
  awk -v k="${key}" -v v="${value}" '
    BEGIN { replaced=0 }
    $0 !~ /^[[:space:]]*#/ && index($0, k "=") == 1 && replaced == 0 {
      print k "=" v
      replaced=1
      next
    }
    { print }
  ' .env > "${tmp_file}"
  mv "${tmp_file}" .env
}

set_env_default() {
  local key="$1"
  local value="$2"
  local allow_blank="${3:-false}"

  if ! env_key_exists "${key}"; then
    printf '%s=%s\n' "${key}" "${value}" >> .env
    return 0
  fi

  if [[ "${allow_blank}" != "true" ]] && ! env_has_value "${key}"; then
    replace_env_value "${key}" "${value}"
  fi
}

json_escape() {
  printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g'
}

sql_escape() {
  printf '%s' "$1" | sed "s/'/''/g"
}

ensure_env() {
  if [[ ! -f .env ]]; then
    if [[ -f .env.example ]]; then
      cp .env.example .env
      log "已从 .env.example 生成 .env。"
    else
      touch .env
      log "已生成空 .env。"
    fi
  fi

  set_env_default MYSQL_ROOT_PASSWORD "local_mysql_root_$(random_secret)"
  set_env_default MYSQL_APP_PASSWORD "local_mysql_app_$(random_secret)"
  set_env_default CLICKHOUSE_DB "crypto_data"
  set_env_default CLICKHOUSE_USER "default"
  set_env_default CLICKHOUSE_PASSWORD "local_clickhouse_$(random_secret)"
  set_env_default REDIS_PASSWORD "" true
  set_env_default JWT_SECRET "$(random_secret)$(random_secret)"
  set_env_default COGNITION_PY_INTERNAL_TOKEN "$(random_secret)"
  set_env_default JAVA_API_INTERNAL_TOKEN "$(random_secret)"
  set_env_default COGNITION_PRINCIPAL_SIGNING_SECRET "$(random_secret)"
  set_env_default GRAFANA_PASSWORD "local_grafana_$(random_secret)"
  # 以下默认值只用于本地启动；生产环境必须注入真实密钥且不得复用这些值。
  set_env_default COGNITION_PY_ENV "dev"
  set_env_default APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD "admin123456"
  set_env_default APP_CONFIG_BOOTSTRAP_ADMIN_RESET_PASSWORD "true"
  set_env_default DRUID_MONITOR_PASSWORD "local_dev_druid_monitor_2026!"
  set_env_default HOST_BIND_IP "127.0.0.1"
  set_env_default POSTGRES_HOST_PORT "15432"
  set_env_default COGNITION_PY_WORKERS "1"
  set_env_default JAVA_OPTS "-Xms128m -Xmx640m -XX:+UseG1GC"
  set_env_default FEATURE_SNAPSHOT_PARALLELISM "1"
  set_env_default DQ_DIAGNOSTIC_PARALLELISM "1"
  set_env_default TRUST_SCORE_PARALLELISM "1"
  set_env_default CROSS_SOURCE_VALIDATOR_PARALLELISM "1"

  # 让系统可以先启动；如果要使用真实 Copilot/Why-Engine LLM 能力，请把这三项换成真实 OpenAI-compatible 配置。
  set_env_default LLM_PRIMARY_BASE_URL "http://localhost:11434/v1"
  set_env_default LLM_PRIMARY_MODEL "local-placeholder"
  set_env_default LLM_PRIMARY_API_KEY "local-dev-placeholder"
  set_env_default LLM_SECONDARY_BASE_URL "" true
  set_env_default LLM_SECONDARY_MODEL "" true
  set_env_default LLM_SECONDARY_API_KEY "" true
}

build_jars() {
  if [[ "${SKIP_MAVEN_BUILD:-false}" == "true" ]]; then
    local required_artifacts=(
      "crypto-api-service/target/crypto-api-service-*.jar"
      "crypto-collector/target/crypto-collector-*.jar"
      "crypto-flink-jobs/target/crypto-flink-jobs-*.jar"
    )
    local artifact_pattern
    for artifact_pattern in "${required_artifacts[@]}"; do
      if ! compgen -G "$artifact_pattern" >/dev/null; then
        die "SKIP_MAVEN_BUILD=true 但缺少运行产物：${artifact_pattern}。请移除 SKIP_MAVEN_BUILD 或先执行 mvn -DskipTests package。"
      fi
    done
    warn "SKIP_MAVEN_BUILD=true，跳过 Maven 构建。"
    return 0
  fi

  command -v mvn >/dev/null 2>&1 || die "找不到 mvn。请先安装 Maven，或设置 SKIP_MAVEN_BUILD=true 使用已有 target 产物。"
  log "构建 Java/Flink jar（跳过测试）..."
  python3 tools/quality/bootstrap_mybatis_backport.py
  mvn -DskipTests package
}

ensure_frontend_npm_dependencies() {
  command -v npm >/dev/null 2>&1 || die "找不到 npm，无法启动本机前端。请先安装 Node.js/npm。"

  if [[ -x crypto-frontend/node_modules/.bin/vite ]]; then
    log "前端 npm 依赖已存在，跳过安装。"
    return 0
  fi

  log "安装/修复前端 npm 依赖（使用官方 npm registry）..."
  (
    cd crypto-frontend
    npm install \
      --registry=https://registry.npmjs.org \
      --replace-registry-host=always \
      --no-audit \
      --no-fund \
      --fetch-retries=5 \
      --fetch-retry-mintimeout=20000 \
      --fetch-retry-maxtimeout=120000
  )

  [[ -x crypto-frontend/node_modules/.bin/vite ]] || die "npm install 后仍找不到 node_modules/.bin/vite，请查看 npm 输出。"
}

prepare_frontend_docker_build() {
  if [[ "${FRONTEND_REBUILD:-false}" != "true" && -f crypto-frontend/dist/index.html ]]; then
    log "检测到 crypto-frontend/dist，直接用于前端镜像。设置 FRONTEND_REBUILD=true 可强制重建。"
    return 0
  fi

  command -v npm >/dev/null 2>&1 || die "找不到 npm，且 crypto-frontend/dist 不存在，无法构建前端。"
  log "构建前端 dist..."
  if (
    cd crypto-frontend
    if [[ ! -x node_modules/.bin/vite ]]; then
      npm ci \
        --registry=https://registry.npmjs.org \
        --replace-registry-host=always \
        --fetch-retries=5 \
        --fetch-retry-mintimeout=20000 \
        --fetch-retry-maxtimeout=120000
    fi
    npm run build
  ); then
    return 0
  fi

  if [[ -f crypto-frontend/dist/index.html ]]; then
    warn "前端重建失败，但已有 crypto-frontend/dist，继续使用现有静态资源启动。"
    return 0
  fi

  die "前端构建失败，且 crypto-frontend/dist 不存在。"
}

prepare_frontend() {
  if [[ "${FRONTEND_MODE}" == "npm" ]]; then
    ensure_frontend_npm_dependencies
    return 0
  fi

  prepare_frontend_docker_build
}

frontend_npm_pid() {
  [[ -f "${FRONTEND_NPM_PID_FILE}" ]] || return 1
  sed -n '1p' "${FRONTEND_NPM_PID_FILE}"
}

frontend_npm_is_running() {
  local pid
  pid="$(frontend_npm_pid 2>/dev/null || true)"
  [[ -n "${pid}" ]] || return 1
  kill -0 "${pid}" >/dev/null 2>&1
}

stop_frontend_npm() {
  local pid
  local attempt

  pid="$(frontend_npm_pid 2>/dev/null || true)"
  if [[ -n "${pid}" ]] && kill -0 "${pid}" >/dev/null 2>&1; then
    log "停止 npm 前端进程：PID ${pid}"
    kill "${pid}" >/dev/null 2>&1 || true
    for attempt in 1 2 3 4 5; do
      if ! kill -0 "${pid}" >/dev/null 2>&1; then
        break
      fi
      sleep 1
    done
    if kill -0 "${pid}" >/dev/null 2>&1; then
      kill -9 "${pid}" >/dev/null 2>&1 || true
    fi
  fi

  rm -f "${FRONTEND_NPM_PID_FILE}"
  stop_frontend_port_pids_if_ours >/dev/null 2>&1 || true
}

frontend_port_pids() {
  if command -v lsof >/dev/null 2>&1; then
    lsof -nP -tiTCP:"${FRONTEND_NPM_PORT}" -sTCP:LISTEN 2>/dev/null || true
  fi
}

frontend_pid_is_ours() {
  local pid="$1"
  local command_line

  command_line="$(ps -p "${pid}" -o command= 2>/dev/null || true)"
  [[ "${command_line}" == *"${ROOT_DIR}/crypto-frontend"* || "${command_line}" == *"npm run dev"* || "${command_line}" == *"node_modules/.bin/vite"* ]]
}

stop_frontend_port_pids_if_ours() {
  local pid
  local stopped=false

  while IFS= read -r pid; do
    [[ -n "${pid}" ]] || continue
    if ! frontend_pid_is_ours "${pid}"; then
      return 1
    fi
  done < <(frontend_port_pids)

  while IFS= read -r pid; do
    [[ -n "${pid}" ]] || continue
    warn "清理残留 npm 前端监听进程：PID ${pid}"
    kill "${pid}" >/dev/null 2>&1 || true
    stopped=true
  done < <(frontend_port_pids)

  if [[ "${stopped}" == "true" ]]; then
    sleep 2
  fi
  return 0
}

start_frontend_npm() {
  local pids
  local pid

  ensure_frontend_npm_dependencies
  mkdir -p "$(dirname "${FRONTEND_NPM_PID_FILE}")" "$(dirname "${FRONTEND_NPM_LOG_FILE}")"

  if wait_http "${FRONTEND_HEALTH_URL}" "npm 前端" 5; then
    pid="$(frontend_port_pids | head -n 1)"
    [[ -n "${pid}" ]] && printf '%s\n' "${pid}" > "${FRONTEND_NPM_PID_FILE}"
    if frontend_npm_is_running; then
      log "复用已启动的 npm 前端进程：PID $(frontend_npm_pid)"
    else
      log "检测到 ${FRONTEND_URL} 已可访问，复用当前监听进程。"
    fi
    return 0
  fi

  stop_frontend_npm

  pids="$(frontend_port_pids)"
  if [[ -n "${pids}" ]]; then
    if stop_frontend_port_pids_if_ours; then
      pids="$(frontend_port_pids)"
    fi
    if [[ -n "${pids}" ]]; then
      die "端口 ${FRONTEND_NPM_PORT} 已被占用，但 ${FRONTEND_URL} 无法访问。占用 PID：${pids}"
    fi
  fi

  log "启动 npm 前端：${FRONTEND_URL}"
  : > "${FRONTEND_NPM_LOG_FILE}"
  if command -v python3 >/dev/null 2>&1; then
    python3 - \
      "${ROOT_DIR}/crypto-frontend" \
      "${FRONTEND_NPM_LOG_FILE}" \
      "$(command -v npm)" \
      "${FRONTEND_HOST}" \
      "${FRONTEND_NPM_PORT}" \
      "${FRONTEND_NPM_PID_FILE}" <<'PY' >/dev/null
import os
import subprocess
import sys

frontend_dir, log_path, npm_bin, host, port, pid_file = sys.argv[1:]
os.makedirs(os.path.dirname(log_path), exist_ok=True)
os.makedirs(os.path.dirname(pid_file), exist_ok=True)

log = open(log_path, "ab", buffering=0)
process = subprocess.Popen(
    [npm_bin, "run", "dev", "--", "--host", host, "--port", port],
    cwd=frontend_dir,
    stdin=subprocess.DEVNULL,
    stdout=log,
    stderr=subprocess.STDOUT,
    start_new_session=True,
    close_fds=True,
)

with open(pid_file, "w", encoding="utf-8") as fh:
    fh.write(f"{process.pid}\n")
PY
  elif command -v setsid >/dev/null 2>&1; then
    (
      cd crypto-frontend
      setsid npm run dev -- --host "${FRONTEND_HOST}" --port "${FRONTEND_NPM_PORT}" > "${FRONTEND_NPM_LOG_FILE}" 2>&1 &
      printf '%s\n' "$!" > "${FRONTEND_NPM_PID_FILE}"
    )
  else
    (
      cd crypto-frontend
      nohup npm run dev -- --host "${FRONTEND_HOST}" --port "${FRONTEND_NPM_PORT}" > "${FRONTEND_NPM_LOG_FILE}" 2>&1 &
      printf '%s\n' "$!" > "${FRONTEND_NPM_PID_FILE}"
    )
  fi

  if wait_http "${FRONTEND_HEALTH_URL}" "npm 前端" 90; then
    pid="$(frontend_port_pids | head -n 1)"
    [[ -n "${pid}" ]] && printf '%s\n' "${pid}" > "${FRONTEND_NPM_PID_FILE}"
    return 0
  fi

  warn "npm 前端日志：${FRONTEND_NPM_LOG_FILE}"
  tail -120 "${FRONTEND_NPM_LOG_FILE}" || true
  die "npm 前端未在 90s 内就绪。"
}

stop_heavy_services() {
  log "停掉本地最小运行不需要的重服务：${OPTIONAL_HEAVY_SERVICES[*]}"
  compose stop "${OPTIONAL_HEAVY_SERVICES[@]}" >/dev/null 2>&1 || true
}

wait_http() {
  local url="$1"
  local label="$2"
  local timeout="${3:-${READY_TIMEOUT_SECONDS}}"
  local deadline=$((SECONDS + timeout))

  command -v curl >/dev/null 2>&1 || die "找不到 curl，无法做启动后健康校验。"
  while (( SECONDS < deadline )); do
    if curl -fsS --max-time 5 "${url}" >/dev/null 2>&1; then
      log "${label} 已就绪：${url}"
      return 0
    fi
    sleep 2
  done
  return 1
}

wait_container_completed() {
  local container="$1"
  local label="$2"
  local timeout="${3:-180}"
  local deadline=$((SECONDS + timeout))
  local state status exit_code

  while (( SECONDS < deadline )); do
    state="$(runtime inspect "${container}" --format '{{.State.Status}} {{.State.ExitCode}}' 2>/dev/null || true)"
    status="${state%% *}"
    exit_code="${state##* }"

    if [[ "${status}" == "exited" ]]; then
      if [[ "${exit_code}" == "0" ]]; then
        log "${label} 已完成。"
        return 0
      fi
      warn "${label} 退出码为 ${exit_code}。"
      return 1
    fi

    if [[ "${status}" == "dead" ]]; then
      warn "${label} 容器状态为 dead。"
      return 1
    fi

    sleep 2
  done
  warn "${label} 在 ${timeout}s 内没有完成。"
  return 1
}

mysql_root_login() {
  local password
  password="$(env_get MYSQL_ROOT_PASSWORD 2>/dev/null || true)"
  [[ -n "${password}" ]] || return 1
  compose exec -T mysql mysql -uroot -p"${password}" -e "SELECT 1" >/dev/null 2>&1
}

wait_mysql_root_login() {
  local timeout="${1:-120}"
  local deadline=$((SECONDS + timeout))

  while (( SECONDS < deadline )); do
    if mysql_root_login; then
      log "MySQL root 登录校验通过。"
      return 0
    fi
    sleep 2
  done
  return 1
}

mysql_migrator_auth_failed() {
  compose logs mysql-migrator 2>/dev/null | grep -Eq "ERROR 1045|Access denied for user 'root'"
}

mysql_volume_name() {
  local inspected
  local project
  local candidate

  inspected="$(runtime inspect crypto-mysql --format '{{range .Mounts}}{{if eq .Destination "/var/lib/mysql"}}{{.Name}}{{end}}{{end}}' 2>/dev/null || true)"
  if [[ -n "${inspected}" ]]; then
    printf '%s\n' "${inspected}"
    return 0
  fi

  project="${COMPOSE_PROJECT_NAME:-$(basename "${ROOT_DIR}")}"
  for candidate in "${project}_mysql-data" "crypto_mysql-data" "mysql-data"; do
    if runtime volume inspect "${candidate}" >/dev/null 2>&1; then
      printf '%s\n' "${candidate}"
      return 0
    fi
  done

  runtime volume ls --format '{{.Name}}' | awk '/(^|_)mysql-data$/ { print; exit }'
}

sync_mysql_root_password() {
  local volume_name
  local root_password
  local root_sql
  local reset_container="crypto-mysql-password-reset"
  local rc=0

  root_password="$(env_get MYSQL_ROOT_PASSWORD 2>/dev/null || true)"
  [[ -n "${root_password}" ]] || die "MYSQL_ROOT_PASSWORD 为空，无法修复 MySQL 本地卷密码。"

  volume_name="$(mysql_volume_name)"
  [[ -n "${volume_name}" ]] || die "找不到 mysql-data 数据卷，无法修复 MySQL 本地卷密码。"

  warn "检测到 MySQL 数据卷密码与 .env 不一致，正在保留数据并同步 root 密码..."
  compose stop mysql mysql-migrator crypto-api crypto-collector crypto-frontend >/dev/null 2>&1 || true
  runtime rm -f "${reset_container}" >/dev/null 2>&1 || true

  runtime run -d \
    --name "${reset_container}" \
    -v "${volume_name}:/var/lib/mysql" \
    mysql:8.0 \
    --default-authentication-plugin=mysql_native_password \
    --skip-grant-tables \
    --skip-networking >/dev/null

  local deadline=$((SECONDS + 120))
  while (( SECONDS < deadline )); do
    if runtime exec "${reset_container}" mysqladmin ping --silent >/dev/null 2>&1; then
      break
    fi
    sleep 2
  done

  if (( SECONDS >= deadline )); then
    runtime rm -f "${reset_container}" >/dev/null 2>&1 || true
    die "MySQL 密码修复容器未能启动。"
  fi

  root_sql="$(sql_escape "${root_password}")"
  if ! runtime exec -i "${reset_container}" sh -c "mysql -uroot" <<SQL
FLUSH PRIVILEGES;
CREATE USER IF NOT EXISTS 'root'@'localhost' IDENTIFIED WITH mysql_native_password BY '${root_sql}';
ALTER USER 'root'@'localhost' IDENTIFIED WITH mysql_native_password BY '${root_sql}';
CREATE USER IF NOT EXISTS 'root'@'%' IDENTIFIED WITH mysql_native_password BY '${root_sql}';
ALTER USER 'root'@'%' IDENTIFIED WITH mysql_native_password BY '${root_sql}';
GRANT ALL PRIVILEGES ON *.* TO 'root'@'%' WITH GRANT OPTION;
FLUSH PRIVILEGES;
SQL
  then
    rc=1
  fi

  runtime stop "${reset_container}" >/dev/null 2>&1 || true
  runtime rm -f "${reset_container}" >/dev/null 2>&1 || true
  compose rm -sf mysql mysql-migrator >/dev/null 2>&1 || true

  if [[ "${rc}" == "0" ]]; then
    log "MySQL root 密码已同步到 .env 当前值。"
    return 0
  fi
  return 1
}

start_init_services() {
  log "执行 Kafka topic 初始化及数据库迁移..."
  compose up -d --build "${INIT_SERVICES[@]}"

  wait_container_completed crypto-kafka-topic-init "Kafka topic 初始化" 180 || {
    compose logs --tail=120 kafka-topic-init || true
    die "Kafka topic 初始化失败。"
  }

  wait_container_completed crypto-clickhouse-migrator "ClickHouse 模式迁移" "${READY_TIMEOUT_SECONDS}" || {
    compose logs --tail=120 clickhouse-migrator || true
    die "ClickHouse 模式迁移未完成。"
  }

  if wait_container_completed crypto-mysql-migrator "MySQL schema 初始化" 240; then
    return 0
  fi

  if mysql_migrator_auth_failed || ! mysql_root_login; then
    sync_mysql_root_password || die "MySQL root 密码自动修复失败。"
    compose up -d --build mysql
    wait_mysql_root_login 120 || die "MySQL root 登录仍然失败。"
    compose rm -sf mysql-migrator >/dev/null 2>&1 || true
    compose up -d --build mysql-migrator
    wait_container_completed crypto-mysql-migrator "MySQL schema 初始化" 240 || {
      compose logs --tail=160 mysql-migrator || true
      die "MySQL schema 初始化失败。"
    }
    return 0
  fi

  compose logs --tail=160 mysql-migrator || true
  die "MySQL schema 初始化失败。"
}

start_core_services() {
  log "启动基础设施服务..."
  compose up -d --build "${INFRA_SERVICES[@]}"

  if ! wait_mysql_root_login 120; then
    sync_mysql_root_password || die "MySQL root 密码自动修复失败。"
    compose up -d --build mysql
    wait_mysql_root_login 120 || die "MySQL root 登录仍然失败。"
  fi

  start_init_services

  log "启动应用层服务..."
  compose up -d --build "${APP_SERVICES[@]}"

  if [[ "${FRONTEND_MODE}" == "npm" ]]; then
    compose stop crypto-frontend >/dev/null 2>&1 || true
    start_frontend_npm
  fi
}

submit_flink_jobs() {
  if [[ "${SKIP_FLINK_SUBMIT:-false}" == "true" ]]; then
    warn "SKIP_FLINK_SUBMIT=true，跳过 Flink 作业提交。"
    return 0
  fi

  if ! wait_http "${FLINK_UI_URL}" "Flink UI" 120; then
    warn "Flink UI 未就绪，跳过本次作业提交。服务页面和登录不受影响。"
    return 0
  fi

  local attempt
  for attempt in 1 2 3; do
    log "提交 7 个核心 Flink 作业（第 ${attempt}/3 次）..."
    if compose run --rm --no-deps \
      -e FLINK_SUBMITTER_WATCH_MODE=false \
      -e FLINK_INCLUDE_ARBITRAGE_JOB=false \
      -e FEATURE_SNAPSHOT_PARALLELISM="${FEATURE_SNAPSHOT_PARALLELISM:-1}" \
      -e DQ_DIAGNOSTIC_PARALLELISM="${DQ_DIAGNOSTIC_PARALLELISM:-1}" \
      -e TRUST_SCORE_PARALLELISM="${TRUST_SCORE_PARALLELISM:-1}" \
      -e CROSS_SOURCE_VALIDATOR_PARALLELISM="${CROSS_SOURCE_VALIDATOR_PARALLELISM:-1}" \
      flink-job-submitter; then
      return 0
    fi
    sleep 10
  done

  if [[ "${STRICT_FLINK_SUBMIT:-true}" == "true" ]]; then
    die "Flink 作业提交失败。"
  fi
  warn "Flink 作业提交失败；STRICT_FLINK_SUBMIT=false 仅保留前端/API 调试，不代表数据管线就绪。"
}

verify_ready() {
  wait_http "${API_HEALTH_URL}" "API" "${READY_TIMEOUT_SECONDS}" || {
    compose logs --tail=200 crypto-api || true
    die "API 未在 ${READY_TIMEOUT_SECONDS}s 内就绪。"
  }

  wait_http "${FRONTEND_HEALTH_URL}" "前端" 90 || {
    if [[ "${FRONTEND_MODE}" == "npm" ]]; then
      tail -120 "${FRONTEND_NPM_LOG_FILE}" || true
    else
      compose logs --tail=120 crypto-frontend || true
    fi
    die "前端未在 90s 内就绪。"
  }

  wait_http "${PYTHON_HEALTH_URL}" "Python AI" 90 || warn "Python AI 暂未就绪；页面和登录已继续校验。"
  wait_http "${CLICKHOUSE_HEALTH_URL}" "ClickHouse" 60 || warn "ClickHouse 暂未通过 HTTP ping。"
}

verify_frontend_page() {
  local index_file
  local asset
  local asset_path
  local asset_failed=false

  index_file="$(mktemp)"
  if ! curl -fsS --max-time 10 "${FRONTEND_URL}/" -o "${index_file}"; then
    rm -f "${index_file}"
    die "前端首页无法打开：${FRONTEND_URL}/"
  fi

  if ! grep -q '</html>' "${index_file}"; then
    rm -f "${index_file}"
    die "前端首页返回内容不完整。"
  fi

  while IFS= read -r asset; do
    asset_path="${asset#src=\"}"
    asset_path="${asset_path#href=\"}"
    asset_path="${asset_path%\"}"
    case "${asset_path}" in
      /assets/*|/src/*)
        if ! curl -fsS --max-time 10 "${FRONTEND_URL}${asset_path}" >/dev/null; then
          warn "前端静态资源不可访问：${asset_path}"
          asset_failed=true
        fi
        ;;
      /favicon*|/manifest*)
        if ! curl -fsS --max-time 10 "${FRONTEND_URL}${asset_path}" >/dev/null; then
          warn "前端可选资源不可访问：${asset_path}"
        fi
        ;;
    esac
  done < <(grep -Eo 'src="[^"]+"|href="[^"]+"' "${index_file}")

  rm -f "${index_file}"

  if [[ "${asset_failed}" == "true" ]]; then
    die "前端首页存在不可访问的静态资源。"
  fi

  log "前端首页和静态资源校验通过：${FRONTEND_URL}/"
}

verify_login() {
  local username="admin"
  local password
  local payload
  local response

  password="$(env_get APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD 2>/dev/null || printf 'admin123456')"
  payload="{\"username\":\"$(json_escape "${username}")\",\"password\":\"$(json_escape "${password}")\"}"

  response="$(curl -fsS --max-time 10 \
    -H "Content-Type: application/json" \
    -d "${payload}" \
    "${API_LOGIN_URL}" 2>&1 || true)"

  if printf '%s' "${response}" | grep -q '"accessToken"'; then
    log "默认管理员同源登录校验通过：${username}（密码未写入日志）"
    return 0
  fi

  warn "默认管理员登录接口未返回 accessToken（响应正文不写入日志）。"
  die "默认管理员登录校验失败。"
}

maybe_open_frontend() {
  if [[ "${OPEN_BROWSER:-false}" != "true" ]]; then
    return 0
  fi

  if command -v open >/dev/null 2>&1; then
    open "${FRONTEND_URL}" >/dev/null 2>&1 || true
  elif command -v xdg-open >/dev/null 2>&1; then
    xdg-open "${FRONTEND_URL}" >/dev/null 2>&1 || true
  fi
}

print_status() {
  local frontend_pid
  frontend_pid="$(frontend_npm_pid 2>/dev/null || true)"

  log "当前核心服务状态："
  compose ps "${CORE_SERVICES[@]}" || true

  cat <<EOF

访问地址：
  前端:       ${FRONTEND_URL}
  API:        ${API_HEALTH_URL}
  Flink UI:   ${FLINK_UI_URL}
  Python AI:  ${PYTHON_HEALTH_URL}
  ClickHouse: ${CLICKHOUSE_HEALTH_URL}

默认登录：
  用户名: admin
  密码:   使用 .env 中的 APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD（不会回显）

说明：
  - 当前前端模式：${FRONTEND_MODE}
  - npm 前端 PID：${frontend_pid:-未记录}
  - npm 前端日志：${FRONTEND_NPM_LOG_FILE}
  - 如果本地 MySQL 数据卷的旧 root 密码与 .env 不一致，脚本会保留数据并自动同步密码后重试。
  - 如果要使用真实 Copilot/Why-Engine LLM，请编辑 .env 中的 LLM_PRIMARY_BASE_URL / LLM_PRIMARY_MODEL / LLM_PRIMARY_API_KEY 后重新运行本脚本。
EOF
}

down_stack() {
  if [[ "${FRONTEND_MODE}" == "npm" ]]; then
    stop_frontend_npm
  fi
  log "停止本项目 compose 服务（保留数据卷）..."
  compose down
}

logs_stack() {
  if [[ "${FRONTEND_MODE}" == "npm" ]]; then
    warn "npm 前端日志文件：${FRONTEND_NPM_LOG_FILE}"
  fi
  compose logs -f "${CORE_SERVICES[@]}"
}

run_up() {
  validate_frontend_mode
  ensure_container_runtime
  ensure_env
  prepare_frontend
  build_jars
  stop_heavy_services
  start_core_services
  verify_ready
  verify_frontend_page
  verify_login
  submit_flink_jobs
  maybe_open_frontend
  print_status
}

case "${MODE}" in
  up)
    run_up
    ;;
  frontend)
    validate_frontend_mode
    [[ "${FRONTEND_MODE}" == "npm" ]] || die "frontend 模式只支持 FRONTEND_MODE=npm。"
    ensure_env
    start_frontend_npm
    verify_frontend_page
    verify_login
    print_status
    ;;
  stop-frontend)
    stop_frontend_npm
    ;;
  submit-flink)
    validate_frontend_mode
    ensure_container_runtime
    ensure_env
    submit_flink_jobs
    ;;
  check)
    validate_frontend_mode
    ensure_container_runtime
    ensure_env
    verify_ready
    verify_frontend_page
    verify_login
    print_status
    ;;
  ps)
    validate_frontend_mode
    ensure_container_runtime
    compose ps
    if [[ "${FRONTEND_MODE}" == "npm" ]]; then
      printf '\nnpm 前端：%s\n' "${FRONTEND_URL}"
      printf 'PID：%s\n' "$(frontend_npm_pid 2>/dev/null || printf '未记录')"
      printf '日志：%s\n' "${FRONTEND_NPM_LOG_FILE}"
    fi
    ;;
  logs)
    validate_frontend_mode
    ensure_container_runtime
    logs_stack
    ;;
  down)
    validate_frontend_mode
    ensure_container_runtime
    down_stack
    ;;
  *)
    cat <<'EOF'
用法：
  bash scripts/local-minimal-up.sh              # 构建并启动本地最小完整系统，并校验页面/API/登录
  bash scripts/local-minimal-up.sh frontend     # 只启动/复用 npm 前端，并校验页面和登录
  bash scripts/local-minimal-up.sh stop-frontend # 只停止 npm 前端
  bash scripts/local-minimal-up.sh check        # 只校验前端、API 和默认管理员登录
  bash scripts/local-minimal-up.sh submit-flink # 只重新提交核心 Flink 作业
  bash scripts/local-minimal-up.sh ps           # 查看容器状态
  bash scripts/local-minimal-up.sh logs         # 查看核心服务日志
  bash scripts/local-minimal-up.sh down         # 停止服务，保留数据卷

可选：
  FRONTEND_MODE=npm bash scripts/local-minimal-up.sh      # 默认：后端用 compose，前端用 npm/Vite，端口 5173
  FRONTEND_MODE=docker bash scripts/local-minimal-up.sh   # 可选：前端仍使用 compose/Nginx，端口 38000
  SKIP_MAVEN_BUILD=true bash scripts/local-minimal-up.sh
  FRONTEND_REBUILD=true bash scripts/local-minimal-up.sh
  SKIP_FLINK_SUBMIT=true bash scripts/local-minimal-up.sh
  OPEN_BROWSER=true bash scripts/local-minimal-up.sh
EOF
    exit 2
    ;;
esac
