#!/usr/bin/env bash
#
# 后端「源码 → 运行」一键重部署
# ============================================================
# 解决问题：api/collector/flink-jobs 的镜像用 `COPY target/*.jar`（拷宿主构建产物），
# 而 docker-compose 仅 `up` 既有镜像 —— 后端 commit 后若不重建 jar+镜像，运行态会长期陈旧
# （本仓库曾出现 3 个镜像落后于源码，导致对话整链 404 / DQ 评分恒 0 / Flink 找不到 jar）。
# 本脚本把「改完后端」可靠地推到「运行态」：构建 jar → 构建镜像 → 起栈 → 提交 Flink 作业。幂等。
#
# 用法：
# bash scripts/redeploy.sh                 # 全量：mvn 打包 + 构建镜像 + 起栈 + 提交作业
# bash scripts/redeploy.sh api collector   # 仅重建指定模块（jar+镜像）后起栈
# bash scripts/redeploy.sh --skip-build     # 跳过 mvn（target 已是最新）直接构建镜像+起栈
# FLINK_SCALE_WORKER=true bash scripts/redeploy.sh crypto-flink-jobs  # 显式启用第二个 TaskManager
#
# 依赖：JDK21（自动探测）、mvn、podman + podman compose。从仓库任意位置运行。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

log()  { printf '\033[1;36m[redeploy]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[redeploy]\033[0m %s\n' "$*"; }
die()  { printf '\033[1;31m[redeploy] %s\033[0m\n' "$*"; exit 1; }

# ── 探测 JDK21（Lombok 在 JDK24+ 崩溃，必须 21..23）────────────
detect_jdk21() {
  if [ -n "${JAVA_HOME:-}" ] && "$JAVA_HOME/bin/java" -version 2>&1 | grep -q '"21'; then
    echo "$JAVA_HOME"; return
  fi
  for d in /Library/Java/JavaVirtualMachines/jdk-21*.jdk/Contents/Home \
           /usr/lib/jvm/java-21-* "$HOME/.sdkman/candidates/java/21"*; do
    [ -x "$d/bin/java" ] && { echo "$d"; return; }
  done
  if command -v /usr/libexec/java_home >/dev/null 2>&1; then
    /usr/libexec/java_home -v 21 2>/dev/null && return
  fi
  echo ""
}

SKIP_BUILD=0
FLINK_SCALE_WORKER="${FLINK_SCALE_WORKER:-false}"
MODULES=()
for a in "$@"; do
  case "$a" in
    --skip-build) SKIP_BUILD=1 ;;
    -*) die "未知参数: $a" ;;
    *) MODULES+=("$a") ;;
  esac
done

# 默认重建所有「拷宿主 jar」的模块
if [ "${#MODULES[@]}" -eq 0 ]; then
  MODULES=(crypto-api-service crypto-collector crypto-flink-jobs)
fi

# 模块 → compose 服务名映射（flink-jobs 无独立服务，jar 经卷挂载给 JM/submitter）
svc_of() {
  case "$1" in
    crypto-api-service) echo "crypto-api" ;;
    crypto-collector)   echo "crypto-collector" ;;
    crypto-flink-jobs)  echo "" ;;   # 无服务，仅产出 jar
    *) echo "" ;;
  esac
}

# ── 1. 构建 jar（JDK21）─────────────────────────────────────
if [ "$SKIP_BUILD" -eq 0 ]; then
  JDK21="$(detect_jdk21)"
  [ -n "$JDK21" ] || die "未找到 JDK21（Lombok 在 JDK24+ 崩溃）。请安装 JDK21 或设置 JAVA_HOME。"
  log "使用 JDK21: $JDK21"
  PL="$(IFS=,; echo "${MODULES[*]}")"
  if [[ ",$PL," == *,crypto-api-service,* ]]; then
    JAVA_HOME="$JDK21" python3 tools/quality/bootstrap_mybatis_backport.py
  fi
  log "mvn 打包模块: $PL（-am 连带依赖，跳测试）…"
  JAVA_HOME="$JDK21" mvn -q clean package -DskipTests -pl "$PL" -am \
    || die "mvn 打包失败"
  log "jar 构建完成"
else
  warn "--skip-build：跳过 mvn，使用 target 现有产物"
fi

# ── 2. 校验 Flink shaded jar 存在（submitter 强依赖）──────────
if printf '%s\n' "${MODULES[@]}" | grep -q crypto-flink-jobs; then
  ls crypto-flink-jobs/target/crypto-flink-jobs-*-shaded.jar >/dev/null 2>&1 \
    || die "Flink shaded jar 缺失，submitter 将无法提交作业。检查 crypto-flink-jobs 构建。"
  log "Flink shaded jar 就位 ✓"
fi

# ── 3. 构建镜像（仅有服务的模块）+ 重建容器 ───────────────────
COMPOSE="podman compose -f docker-compose.yml"
$COMPOSE build clickhouse-migrator
for m in "${MODULES[@]}"; do
  svc="$(svc_of "$m")"
  [ -z "$svc" ] && continue
  log "构建镜像 + 重建容器: $svc …"
  $COMPOSE build "$svc" || die "$svc 镜像构建失败"
  $COMPOSE up -d --force-recreate "$svc" || die "$svc 启动失败"
done

# flink-jobs 变更：重建 JM/TM 以载入新 jar 卷，并强制重提作业
if printf '%s\n' "${MODULES[@]}" | grep -q crypto-flink-jobs; then
  log "flink-jobs 变更：重建 JM/TM 载入新 jar，并重提作业…"
  FLINK_SERVICES=(flink-jobmanager flink-taskmanager)
  if [[ "${FLINK_SCALE_WORKER}" == "true" ]]; then
    FLINK_SERVICES+=(flink-taskmanager-2)
  fi
  $COMPOSE build flink-jobmanager
  $COMPOSE up -d --force-recreate "${FLINK_SERVICES[@]}"
  until curl -sf http://localhost:18081/overview >/dev/null 2>&1; do sleep 4; done
  $COMPOSE up -d --force-recreate flink-job-submitter || true
fi

# ── 4. 收口：用 up.sh 保证全栈健康 + 作业齐全 ─────────────────
log "调用 up.sh 收口（健康门 + 作业齐全校验）…"
bash scripts/up.sh

log "重部署完成 ✓"
