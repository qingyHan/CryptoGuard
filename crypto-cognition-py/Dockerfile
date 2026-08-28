# ============================================================================
# Crypto Cognition Python Sidecar
# 多阶段构建：锁定依赖安装到 venv；运行期仅保留 slim image
# ============================================================================

# ── Builder ──────────────────────────────────────────────────────────────
FROM python:3.12-slim AS builder

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    UV_PROJECT_ENVIRONMENT=/opt/venv

RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /build
COPY pyproject.toml uv.lock README.md ./
COPY src ./src
RUN pip install --no-cache-dir uv==0.12.3 \
    && uv sync --frozen --no-dev

# ── Runtime ─────────────────────────────────────────────────────────────
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PATH="/opt/venv/bin:$PATH" \
    TZ=UTC

RUN apt-get update && apt-get install -y --no-install-recommends \
    curl \
    && rm -rf /var/lib/apt/lists/*

# 非 root 用户（兼容 Rootless Podman/K8s securityContext）
RUN groupadd -r cognition --gid 10001 \
    && useradd -r -u 10001 -g cognition -d /app -s /sbin/nologin cognition

COPY --from=builder /opt/venv /opt/venv
WORKDIR /app

RUN mkdir -p /app/models \
    && chown -R cognition:cognition /app
USER cognition

EXPOSE 8090

HEALTHCHECK --interval=20s --timeout=5s --retries=3 --start-period=15s \
    CMD curl -fsS http://localhost:8090/health || exit 1

# 默认单 worker，避免本地和小规格部署重复占用模型/连接池；高规格环境可显式调大。
CMD ["python", "-m", "crypto_cognition_sidecar"]
