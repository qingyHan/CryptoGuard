# ============================================================================
# Crypto Cognition Python Sidecar
# 多阶段构建：编译期安装依赖到 venv；运行期仅 distroless 风格 slim image
# ============================================================================

# ── Builder ──────────────────────────────────────────────────────────────
FROM python:3.12-slim AS builder

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1

RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /build
COPY requirements.txt .
RUN python -m venv /opt/venv \
    && /opt/venv/bin/pip install --upgrade pip wheel \
    && /opt/venv/bin/pip install -r requirements.txt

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
COPY app /app/app
COPY pyproject.toml requirements.txt /app/

RUN chown -R cognition:cognition /app
USER cognition

EXPOSE 8090

HEALTHCHECK --interval=20s --timeout=5s --retries=3 --start-period=15s \
    CMD curl -fsS http://localhost:8090/health || exit 1

# 生产用 4 worker；ENV WORKERS 可覆盖；reload 仅 dev
CMD ["sh", "-c", "uvicorn app.main:app --host 0.0.0.0 --port 8090 --workers ${WORKERS:-4} --log-level ${LOG_LEVEL:-info}"]
