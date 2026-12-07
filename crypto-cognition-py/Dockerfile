# 当前 CPython 基础镜像基于 Alpine 3.24。先整体更新系统包，再编译使用系统库的扩展。
FROM python:3.12.16-alpine3.24@sha256:c5ba3deef00c7758561a0f03c26f44f10589263d40e732b8748e0d1f38f6dd89 AS python-runtime
RUN sed -i 's|/v3\.24/|/v3.25/|g' /etc/apk/repositories \
    && apk upgrade --no-cache --available \
    && apk add --no-cache sqlite-libs=3.54.1-r0 lz4-libs=1.10.0-r1 \
        libssl3=3.5.10-r0 libcrypto3=3.5.10-r0
# CPython 3.12 对 OpenSSL 仍返回兼容格式的五段元组，版本检查使用实际链接库的版本字符串。
RUN python -c "import sqlite3, ssl; print(sqlite3.sqlite_version, ssl.OPENSSL_VERSION, ssl.OPENSSL_VERSION_INFO); assert sqlite3.sqlite_version == '3.54.1', sqlite3.sqlite_version; assert ssl.OPENSSL_VERSION.split()[:2] == ['OpenSSL', '3.5.10'], ssl.OPENSSL_VERSION"

FROM python-runtime AS native-runtime
RUN apk add --no-cache libpq=19.0-r1

FROM native-runtime AS builder
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    UV_PROJECT_ENVIRONMENT=/opt/venv
WORKDIR /build
RUN apk add --no-cache build-base=0.5-r4 pkgconf=3.0.11-r0 lz4-dev=1.10.0-r1 libpq-dev=19.0-r1 \
    && python -m pip install --no-cache-dir --timeout 60 uv==0.12.19
COPY pyproject.toml uv.lock README.md ./
COPY src ./src
RUN set -eu; \
    PYLZ4_USE_SYSTEM_LZ4=1 uv sync --locked --no-dev --no-editable --extra postgres-native --no-binary-package lz4 --no-binary-package psycopg-c --no-cache; \
    /opt/venv/bin/python -c "import lz4; assert lz4.library_version_string() == '1.10.0'"; \
    site=/opt/venv/lib/python3.12/site-packages; \
    for extension in "$site"/lz4/_version.*.so "$site"/lz4/block/_block.*.so "$site"/lz4/frame/_frame.*.so; do \
        test -f "$extension"; \
        readelf -d "$extension" | grep -F 'Shared library: [liblz4.so.1]'; \
    done; \
    PSYCOPG_IMPL=c /opt/venv/bin/python -c "import importlib.util, psycopg.pq; assert psycopg.pq.__impl__ == 'c'; assert psycopg.pq.version() == 190000; assert importlib.util.find_spec('psycopg_binary') is None"

# Precompile dependencies for cold starts on the read-only runtime filesystem.
RUN /opt/venv/bin/python -m compileall -q -j 2 /opt/venv/lib/python3.12/site-packages

FROM native-runtime AS cleaned-runtime
RUN python -m pip uninstall --yes pip \
    && rm /usr/local/lib/python3.12/ensurepip/_bundled/pip-25.0.1-py3-none-any.whl \
    && /usr/local/bin/python -c "import importlib.util; assert importlib.util.find_spec('pip') is None" \
    && addgroup -S -g 10001 cognition \
    && adduser -S -D -H -u 10001 -G cognition -h /app -s /sbin/nologin cognition \
    && mkdir -p /app/models \
    && chown -R cognition:cognition /app

# 使用包管理器移除运行镜像不需要的 shell 和 applet，保留证书包与基础目录。
FROM cleaned-runtime AS runtime
RUN apk add --no-network --no-scripts alpine-baselayout-data ca-certificates-bundle \
    && for directory in /bin /sbin /usr/bin /usr/sbin; do \
        for link in "$directory"/*; do \
            if [ -L "$link" ] && [ "$(/bin/busybox readlink "$link")" = /bin/busybox ]; then \
                /bin/busybox rm -- "$link"; \
            fi; \
        done; \
    done \
    && exec apk del --no-network --no-scripts alpine-baselayout ca-certificates busybox

# 只交付更新后的文件系统，避免旧系统库留在可分发的基础层。
FROM scratch
COPY --from=runtime / /
COPY --from=cleaned-runtime /etc/passwd /etc/group /etc/
COPY --from=builder /opt/venv /opt/venv
ENV LANG=C.UTF-8 \
    PSYCOPG_IMPL=c \
    PYTHON_VERSION=3.12.16 \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PATH="/opt/venv/bin:/usr/local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin" \
    TZ=UTC
WORKDIR /app
USER cognition
ARG BUILD_REVISION=unknown
LABEL org.opencontainers.image.revision=$BUILD_REVISION
EXPOSE 8090
HEALTHCHECK --interval=20s --timeout=5s --retries=3 --start-period=15s \
    CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://localhost:8090/health', timeout=4)"]
CMD ["python", "-m", "crypto_cognition_sidecar"]
