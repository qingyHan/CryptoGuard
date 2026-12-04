#!/usr/bin/env bash
# ============================================================================
# Refresh-CveSnapshot.sh
# ----------------------------------------------------------------------------
# 重新生成 deps-cve.txt 与 deps-all-cve.txt（仓库根目录），用于
# 的依赖收敛 & CVE 凭据刷新。
#
# 用法：
# ./deploy/scripts/Refresh-CveSnapshot.sh
#
# 前置：
# - Maven 3.8+
# - Java 21+
#
# 输出：
# - deps-cve.txt        仅 com.crypto / com.alibaba / com.baomidou / org.springframework 等关键 GA
# - deps-all-cve.txt    全量传递依赖快照
# - deps-cve-tree.txt   完整依赖树（含冲突标记）
#
# 在 OWASP dependency-check profile 启用时，会同时生成 HTML 报告：
# - target/dependency-check-report.html
# ============================================================================
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

echo "[Refresh-CveSnapshot] Working dir: $ROOT"
python3 tools/quality/bootstrap_mybatis_backport.py

# 1) 全量依赖快照
echo "[1/3] Generating deps-all-cve.txt ..."
mvn -q -T 4 dependency:list -DincludeScope=runtime -DoutputFile="$ROOT/.tmp-deps.txt" -DappendOutput=true 2>&1 | tail -20
if [ -f "$ROOT/.tmp-deps.txt" ]; then
  # 抽出 group:artifact:version 三元组，去重排序
  grep -oE '[a-zA-Z0-9._-]+:[a-zA-Z0-9._-]+:[a-zA-Z0-9._-]+(:[a-zA-Z]+)?' "$ROOT/.tmp-deps.txt" \
    | awk -F: '{print $1":"$2":"$3}' \
    | sort -u > "$ROOT/deps-all-cve.txt"
  rm -f "$ROOT/.tmp-deps.txt"
fi
echo "    → $(wc -l < deps-all-cve.txt) 行依赖记录"

# 2) 关键 GA 子集（用于人工审计）
echo "[2/3] Generating deps-cve.txt (key vendors only) ..."
grep -E '^(com\.crypto|com\.alibaba|com\.baomidou|com\.google|com\.mysql|com\.squareup|org\.apache\.flink|org\.springframework|org\.xerial|ch\.qos|io\.jsonwebtoken|jakarta|org\.apache\.commons)' deps-all-cve.txt > deps-cve.txt
echo "    → $(wc -l < deps-cve.txt) 行关键依赖"

# 3) 完整依赖树（便于排查冲突）
echo "[3/3] Generating deps-cve-tree.txt (full tree with conflicts) ..."
mvn -q -T 4 dependency:tree -Dverbose=true -DoutputFile="$ROOT/deps-cve-tree.txt" 2>&1 | tail -5
echo "    → $(wc -l < deps-cve-tree.txt 2>/dev/null || echo 0) 行依赖树"

# 4) 可选：OWASP dependency-check（profile 控制）
if [ "${RUN_OWASP_CHECK:-0}" = "1" ]; then
  echo "[4/4] Running OWASP dependency-check (this may take 5-10min on first run) ..."
  mvn -Pdep-check -DskipTests verify
  echo "    → target/dependency-check-report.html"
fi

echo ""
echo "[Refresh-CveSnapshot] Done."
echo ""
echo "Next steps:"
echo "  1. Diff deps-all-cve.txt 与上一版本，确认无新的重复 GA"
echo "  2. Diff deps-cve.txt 是否引入新的高危 CVE"
echo "  3. 若需 OWASP HTML 报告：RUN_OWASP_CHECK=1 ./deploy/scripts/Refresh-CveSnapshot.sh"
