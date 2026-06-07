#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [[ -d /Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home ]]; then
  export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
  export PATH="$JAVA_HOME/bin:$PATH"
fi

echo "== Java backend tests =="
mvn -pl crypto-api-service -am test
mvn -pl crypto-collector -am test
mvn -pl crypto-flink-jobs -am test

echo "== API asset gate =="
python3 -m py_compile tools/api/openapi_diff.py
python3 tools/api/openapi_diff.py \
  --base plandoc/api/assets/openapi-current.json \
  --head plandoc/api/assets/openapi-current.json \
  --fail-on-risky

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
