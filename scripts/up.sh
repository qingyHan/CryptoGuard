#!/usr/bin/env bash
#
# 全栈一键启动 / 恢复编排
# ============================================================
# 解决问题：podman machine 重启后（rootless），即便容器有 restart: unless-stopped
# 也不会自动拉起；Flink submitter 以守护模式补提作业，JM 重启后会自动把核心作业补齐。
# 本脚本把「machine 刚启动」恢复到「容器健康 + 7 Flink 作业运行」一步到位，幂等可重复执行。
#
# 用法：
# bash scripts/up.sh            # 启动全栈 + 提交 Flink 作业
# bash scripts/up.sh --no-jobs  # 仅起容器，不提交 Flink 作业
#
# 依赖：podman + podman compose；从仓库根目录运行（脚本会自动 cd 到根）。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

COMPOSE="podman compose -f docker-compose.yml"
SUBMIT_JOBS=1
[ "${1:-}" = "--no-jobs" ] && SUBMIT_JOBS=0

log() { printf '\033[1;36m[up]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[up]\033[0m %s\n' "$*"; }

random_secret() {
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -hex 24
  else
    date +%s | shasum | awk '{print $1}'
  fi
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
  [[ -f .env ]] || return 1
  awk -F= -v k="${key}" '
    $0 !~ /^[[:space:]]*#/ && $1 == k {
      sub(/^[^=]*=/, "", $0)
      if (length($0) > 0) found=1
      exit
    }
    END { if (!found) exit 1 }
  ' .env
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

  if ! env_key_exists "${key}"; then
    printf '%s=%s\n' "${key}" "${value}" >> .env
    return 0
  fi

  if ! env_has_value "${key}"; then
    replace_env_value "${key}" "${value}"
  fi
}

ensure_env() {
  if [[ ! -f .env ]]; then
    if [[ -f .env.example ]]; then
      cp .env.example .env
      log "已从 .env.example 生成 .env"
    else
      touch .env
      warn "未找到 .env.example，已生成空 .env"
    fi
  fi

  set_env_default COGNITION_PY_INTERNAL_TOKEN "$(random_secret)"
  set_env_default JAVA_API_INTERNAL_TOKEN "$(random_secret)"
  set_env_default COGNITION_PRINCIPAL_SIGNING_SECRET "$(random_secret)"
}

ensure_env

# ── 0. 确保 podman machine 在跑 ───────────────────────────────
if ! podman info >/dev/null 2>&1; then
  log "podman machine 未就绪，尝试启动…"
  podman machine start || true
  until podman info >/dev/null 2>&1; do sleep 2; done
fi
log "podman 就绪"

# ── 1. 基础设施层（带健康门）──────────────────────────────────
log "启动基础设施层 (postgres / mysql / redis / clickhouse)…"
$COMPOSE up -d postgres mysql redis clickhouse
for c in crypto-postgres crypto-mysql crypto-redis crypto-clickhouse; do
  log "等待 $c 健康…"
  until podman ps --filter "name=$c" --format '{{.Status}}' | grep -q healthy; do sleep 3; done
done

# ── 2. 消息层 ────────────────────────────────────────────────
log "启动 Kafka + topic 初始化…"
$COMPOSE up -d kafka
until podman ps --filter "name=crypto-kafka" --format '{{.Status}}' | grep -q healthy; do sleep 3; done
$COMPOSE up -d kafka-topic-init || true

# ── 3. 流处理层 (Flink) ──────────────────────────────────────
log "启动 Flink JobManager + TaskManager…"
$COMPOSE build clickhouse-migrator
$COMPOSE up -d flink-jobmanager flink-taskmanager
log "等待 Flink JobManager REST 就绪…"
until curl -sf http://localhost:18081/overview >/dev/null 2>&1; do sleep 4; done

# ── 4. 应用层 ────────────────────────────────────────────────
log "启动应用层 (api / collector / cognition-py / frontend / monitoring)…"
$COMPOSE up -d crypto-api crypto-collector crypto-cognition-py crypto-frontend prometheus grafana
until podman ps --filter "name=crypto-api" --format '{{.Status}}' | grep -q healthy; do sleep 4; done

# ── 5. 提交 Flink 作业（幂等：submitter 内部会先查重）─────────
if [ "$SUBMIT_JOBS" = "1" ]; then
  # 守卫：shaded jar 缺失则 submitter 必失败（曾导致「submitter Exited 但 0 作业」静默断流）
  if ! ls crypto-flink-jobs/target/crypto-flink-jobs-*-shaded.jar >/dev/null 2>&1; then
    warn "⚠ Flink shaded jar 缺失（crypto-flink-jobs/target/）——作业将无法提交。"
    warn "  请先构建：bash scripts/redeploy.sh crypto-flink-jobs   （或全量 redeploy）"
  fi
  RUNNING=$(curl -sf http://localhost:18081/jobs/overview 2>/dev/null | grep -o '"state":"RUNNING"' | grep -c . || true)
  RUNNING=${RUNNING:-0}
  if [ "${RUNNING:-0}" -ge 7 ]; then
    log "已有 $RUNNING 个 Flink 作业在运行，跳过提交"
  else
    log "提交 Flink 作业 (当前运行 ${RUNNING:-0} < 7)…"
    podman start crypto-flink-job-submitter >/dev/null 2>&1 || $COMPOSE up -d flink-job-submitter
    for i in $(seq 1 24); do
      sleep 5
      RUNNING=$(curl -sf http://localhost:18081/jobs/overview 2>/dev/null | grep -o '"state":"RUNNING"' | grep -c . || true)
      RUNNING=${RUNNING:-0}
      [ "${RUNNING:-0}" -ge 7 ] && break
      if podman ps -a --filter "name=crypto-flink-job-submitter" --format '{{.Status}}' | grep -q 'Exited'; then
        warn "⚠ submitter 已退出但作业未齐（${RUNNING:-0}/7）"
        break
      fi
    done
    if [ "${RUNNING:-0}" -ge 7 ]; then
      log "作业提交完成（$RUNNING 运行中）"
    else
      warn "⚠ 提交后仅 ${RUNNING:-0}/7 作业运行 —— 查看 submitter 日志：podman logs crypto-flink-job-submitter"
    fi
  fi
fi

# ── 6. 总览 ──────────────────────────────────────────────────
echo ""
log "全栈状态："
podman ps --format '{{.Names}}\t{{.Status}}' | grep -v Exited | sort
JOBS=$(curl -sf http://localhost:18081/jobs/overview 2>/dev/null | grep -o '"state":"RUNNING"' | grep -c . || true)
echo ""
log "Flink 运行作业数: ${JOBS:-0}"
log "前端: http://localhost:38000  |  API: http://localhost:18080  |  Flink UI: http://localhost:18081  |  Grafana: http://localhost:3001"
log "完成 ✓"
