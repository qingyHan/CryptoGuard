# ============================================================================
# Crypto Cognition Python Sidecar
# 多阶段构建：锁定依赖安装到 venv；运行期仅保留 slim image
# ============================================================================

# ── Builder ──────────────────────────────────────────────────────────────
FROM python:3.12.16-slim-trixie@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016 AS python-runtime

FROM python-runtime AS builder

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    UV_PROJECT_ENVIRONMENT=/opt/venv

WORKDIR /build
RUN pip install --no-cache-dir --timeout 60 uv==0.12.19
COPY pyproject.toml uv.lock README.md ./
COPY src ./src
# 源码更新不重新下载构建工具；依赖缓存只用于构建，不进入运行镜像。
RUN --mount=type=cache,target=/root/.cache/uv \
    uv sync --locked --no-dev --no-editable

# ── Runtime ─────────────────────────────────────────────────────────────
FROM python-runtime

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PATH="/opt/venv/bin:$PATH" \
    TZ=UTC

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
    CMD python -c "import urllib.request; urllib.request.urlopen('http://localhost:8090/health', timeout=4)"

# 默认单 worker，避免本地和小规格部署重复占用模型/连接池；高规格环境可显式调大。
CMD ["python", "-m", "crypto_cognition_sidecar"]
