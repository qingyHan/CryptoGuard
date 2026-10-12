#!/usr/bin/env bash
# CryptoGuard 本地一键启动入口。
#
# 该文件只负责提供稳定、易记的入口；完整的启动、健康检查、登录校验和
# 资源受限编排统一由 local-minimal-up.sh 实现，避免维护两套启动逻辑。
#
# 用法：
#   bash scripts/start-local.sh
#   FRONTEND_MODE=docker bash scripts/start-local.sh
#   SKIP_MAVEN_BUILD=true bash scripts/start-local.sh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ "$#" -eq 0 ]]; then
  exec "${SCRIPT_DIR}/local-minimal-up.sh" up
fi

# 将显式的模式（例如 check、ps、down）原样转交给实现脚本；这样 --help
# 也只会显示帮助，不会误触发完整启动。
exec "${SCRIPT_DIR}/local-minimal-up.sh" "$@"
