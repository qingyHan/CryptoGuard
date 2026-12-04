#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [[ -d /Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home ]]; then
  export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
  export PATH="$JAVA_HOME/bin:$PATH"
fi

echo "== Java backend tests =="
python3 tools/quality/bootstrap_mybatis_backport.py
mvn -pl crypto-api-service -am test
mvn -pl crypto-collector -am test
mvn -pl crypto-flink-jobs -am test

echo "== API contract gate (按域基线 vs 当前代码快照) =="
python3 -m py_compile tools/api/openapi_diff.py
for domain in market analysis backtests paper-trading cognition monitor; do
  head_file="crypto-api-service/target/openapi-${domain}-head.json"
  if [ ! -f "$head_file" ]; then
    echo "missing $head_file (由 *OpenApiContractTest 生成，上方 mvn test 应已产出)" >&2
    exit 1
  fi
  python3 tools/api/openapi_diff.py \
    --base "crypto-api-service/api-baseline/openapi-${domain}-baseline.json" \
    --head "$head_file" \
    --path-prefix "/api/${domain}" \
    --fail-on-risky
done

echo "== Prometheus config gate =="
if command -v podman >/dev/null 2>&1; then
  tmp_prom_dir="$(mktemp -d)"
  trap 'rm -rf "$tmp_prom_dir"' EXIT
  cp -R "$ROOT_DIR/docker/prometheus/." "$tmp_prom_dir/"
  chmod -R a+rX "$tmp_prom_dir"
  podman run --rm --entrypoint promtool \
    -v "$tmp_prom_dir:/etc/prometheus:ro" \
    prom/prometheus:v2.51.0 \
    check config /etc/prometheus/prometheus.yml
elif command -v docker >/dev/null 2>&1; then
  docker run --rm --entrypoint promtool \
    -v "$ROOT_DIR/docker/prometheus:/etc/prometheus:ro" \
    prom/prometheus:v2.51.0 \
    check config /etc/prometheus/prometheus.yml
else
  echo "podman/docker not found; skip Prometheus config gate"
fi

echo "Backend quality gate passed."
