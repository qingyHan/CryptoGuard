#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

MODE="${1:-up}"

FRONTEND_URL="${FRONTEND_URL:-http://localhost:38000}"
FRONTEND_HEALTH_URL="${FRONTEND_HEALTH_URL:-${FRONTEND_URL}/health}"
API_HEALTH_URL="${API_HEALTH_URL:-http://localhost:18080/actuator/health}"
API_LOGIN_URL="${API_LOGIN_URL:-http://localhost:18080/api/auth/login}"
PYTHON_HEALTH_URL="${PYTHON_HEALTH_URL:-http://localhost:18090/health}"
FLINK_UI_URL="${FLINK_UI_URL:-http://localhost:18081}"
CLICKHOUSE_HEALTH_URL="${CLICKHOUSE_HEALTH_URL:-http://localhost:18123/ping}"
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
)

APP_SERVICES=(
  flink-jobmanager
  flink-taskmanager
  crypto-api
  crypto-cognition-py
  crypto-collector
  crypto-frontend
)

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
  set_env_default MYSQL_DATABASE "crypto_analysis"
  set_env_default CLICKHOUSE_DB "crypto_data"
  set_env_default CLICKHOUSE_USER "default"
  set_env_default CLICKHOUSE_PASSWORD "local_clickhouse_$(random_secret)"
  set_env_default REDIS_PASSWORD "" true
  set_env_default JWT_SECRET "$(random_secret)$(random_secret)"
  set_env_default JAVA_INTERNAL_TOKEN "$(random_secret)"
  set_env_default GRAFANA_PASSWORD "local_grafana_$(random_secret)"
  set_env_default APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD "admin123456"
  set_env_default APP_CONFIG_BOOTSTRAP_ADMIN_RESET_PASSWORD "true"
  set_env_default DRUID_MONITOR_PASSWORD "local_dev_druid_monitor_2026!"
  set_env_default HOST_BIND_IP "127.0.0.1"
  set_env_default COGNITION_PY_WORKERS "1"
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
    warn "SKIP_MAVEN_BUILD=true，跳过 Maven 构建。"
    return 0
  fi

  command -v mvn >/dev/null 2>&1 || die "找不到 mvn。请先安装 Maven，或设置 SKIP_MAVEN_BUILD=true 使用已有 target 产物。"
  log "构建 Java/Flink jar（跳过测试）..."
  mvn -DskipTests package
}

build_frontend() {
  if [[ "${SKIP_FRONTEND_BUILD:-false}" == "true" ]]; then
    warn "SKIP_FRONTEND_BUILD=true，跳过前端构建。"
    return 0
  fi

  command -v npm >/dev/null 2>&1 || die "找不到 npm。请先安装 Node.js/npm，或设置 SKIP_FRONTEND_BUILD=true 使用已有 crypto-frontend/dist。"
  log "构建前端静态资源..."
  (
    cd crypto-frontend
    if [[ "${SKIP_FRONTEND_INSTALL:-false}" == "true" ]]; then
      warn "SKIP_FRONTEND_INSTALL=true，跳过 npm ci。"
    elif [[ "${FORCE_FRONTEND_INSTALL:-false}" == "true" || ! -d node_modules ]]; then
      if ! npm ci; then
        if [[ -d node_modules ]]; then
          warn "npm ci 失败，但 node_modules 仍存在，继续使用现有依赖构建。"
        else
          die "npm ci 失败且 node_modules 不存在，无法构建前端。"
        fi
      fi
    else
      log "检测到 crypto-frontend/node_modules，跳过 npm ci。设置 FORCE_FRONTEND_INSTALL=true 可强制重装。"
    fi
    npm run build
  )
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
  log "执行 Kafka topic 与 MySQL schema 初始化..."
  compose up -d --build "${INIT_SERVICES[@]}"

  wait_container_completed crypto-kafka-topic-init "Kafka topic 初始化" 180 || {
    compose logs --tail=120 kafka-topic-init || true
    die "Kafka topic 初始化失败。"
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

  if [[ "${STRICT_FLINK_SUBMIT:-false}" == "true" ]]; then
    die "Flink 作业提交失败。"
  fi
  warn "Flink 作业提交失败，已继续保留前端/API可用状态。设置 STRICT_FLINK_SUBMIT=true 可改为失败即退出。"
}

verify_ready() {
  wait_http "${API_HEALTH_URL}" "API" "${READY_TIMEOUT_SECONDS}" || {
    compose logs --tail=200 crypto-api || true
    die "API 未在 ${READY_TIMEOUT_SECONDS}s 内就绪。"
  }

  wait_http "${FRONTEND_HEALTH_URL}" "前端" 90 || {
    compose logs --tail=120 crypto-frontend || true
    die "前端未在 90s 内就绪。"
  }

  wait_http "${PYTHON_HEALTH_URL}" "Python AI" 90 || warn "Python AI 暂未就绪；页面和登录已继续校验。"
  wait_http "${CLICKHOUSE_HEALTH_URL}" "ClickHouse" 60 || warn "ClickHouse 暂未通过 HTTP ping。"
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
    log "默认管理员登录校验通过：${username} / ${password}"
    return 0
  fi

  warn "默认管理员登录接口响应：${response}"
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
  local password
  password="$(env_get APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD 2>/dev/null || printf 'admin123456')"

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
  密码:   ${password}

说明：
  - 脚本会先构建前端 dist，再构建镜像，避免 crypto-frontend 容器缺静态资源。
  - 如果本地 MySQL 数据卷的旧 root 密码与 .env 不一致，脚本会保留数据并自动同步密码后重试。
  - 如果要使用真实 Copilot/Why-Engine LLM，请编辑 .env 中的 LLM_PRIMARY_BASE_URL / LLM_PRIMARY_MODEL / LLM_PRIMARY_API_KEY 后重新运行本脚本。
EOF
}

down_stack() {
  log "停止本项目 compose 服务（保留数据卷）..."
  compose down
}

logs_stack() {
  compose logs -f "${CORE_SERVICES[@]}"
}

run_up() {
  ensure_container_runtime
  ensure_env
  build_frontend
  build_jars
  stop_heavy_services
  start_core_services
  verify_ready
  verify_login
  submit_flink_jobs
  maybe_open_frontend
  print_status
}

case "${MODE}" in
  up)
    run_up
    ;;
  submit-flink)
    ensure_container_runtime
    ensure_env
    submit_flink_jobs
    ;;
  check)
    ensure_container_runtime
    ensure_env
    verify_ready
    verify_login
    print_status
    ;;
  ps)
    ensure_container_runtime
    compose ps
    ;;
  logs)
    ensure_container_runtime
    logs_stack
    ;;
  down)
    ensure_container_runtime
    down_stack
    ;;
  *)
    cat <<'EOF'
用法：
  ./scripts/local-minimal-up.sh              # 构建并启动本地最小完整系统，并校验页面/API/登录
  ./scripts/local-minimal-up.sh check        # 只校验前端、API 和默认管理员登录
  ./scripts/local-minimal-up.sh submit-flink # 只重新提交核心 Flink 作业
  ./scripts/local-minimal-up.sh ps           # 查看容器状态
  ./scripts/local-minimal-up.sh logs         # 查看核心服务日志
  ./scripts/local-minimal-up.sh down         # 停止服务，保留数据卷

可选：
  SKIP_MAVEN_BUILD=true ./scripts/local-minimal-up.sh
  FORCE_FRONTEND_INSTALL=true ./scripts/local-minimal-up.sh
  SKIP_FRONTEND_INSTALL=true ./scripts/local-minimal-up.sh
  SKIP_FRONTEND_BUILD=true ./scripts/local-minimal-up.sh
  SKIP_FLINK_SUBMIT=true ./scripts/local-minimal-up.sh
  OPEN_BROWSER=true ./scripts/local-minimal-up.sh
EOF
    exit 2
    ;;
esac
