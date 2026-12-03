FROM scratch AS log4j-artifacts
ADD --checksum=sha256:95c05328baf62c783b34151df28a23416de871d5cc0170647a6513001f9c46b7 --chmod=0644 https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-1.2-api/2.25.6/log4j-1.2-api-2.25.6.jar /log4j/log4j-1.2-api-2.25.6.jar
ADD --checksum=sha256:601f1c52f6a0faf547917a70f488f7207cd18f201f3592b267bea42da7424a54 --chmod=0644 https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-api/2.25.6/log4j-api-2.25.6.jar /log4j/log4j-api-2.25.6.jar
ADD --checksum=sha256:743a2167087f215799e6db0473c2360a1cd9660392215f440ea7d599676970c8 --chmod=0644 https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-core/2.25.6/log4j-core-2.25.6.jar /log4j/log4j-core-2.25.6.jar
ADD --checksum=sha256:28829b6c472a93f14057c8d0176bacb52173f540932c5f151b83742e167399ed --chmod=0644 https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-slf4j-impl/2.25.6/log4j-slf4j-impl-2.25.6.jar /log4j/log4j-slf4j-impl-2.25.6.jar

FROM flink:2.0.2-scala_2.12-java21@sha256:732f6ac8d03ec559b150062006e159d14ccf4f9c2f5987d68d1a41c9a7ebe476

# Flink 2.0.2 使用 SLF4J 1.7，保留对应的 Log4j 绑定和 1.2 兼容桥。
RUN set -eu; \
    set -- /opt/flink/lib/log4j-*.jar; \
    test "$#" -eq 4; \
    for component in api core 1.2-api slf4j-impl; do \
        test -f "/opt/flink/lib/log4j-$component-2.24.3.jar"; \
    done; \
    rm -- "$@"
COPY --from=log4j-artifacts /log4j/ /opt/flink/lib/

# 提交器按 JSON 读取实例清单和规则版本，读取失败时禁止以空清单继续提交。
RUN apt-get update && apt-get install -y --no-install-recommends jq \
    && rm -rf /var/lib/apt/lists/*

# Remove jdk.compiler exports that are unavailable in this runtime image and
# keep the remaining required --add-opens/--add-exports flags intact.
RUN set -eux; \
    sed -i 's# --add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED##g' /opt/flink/conf/config.yaml; \
    sed -i 's# --add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED##g' /opt/flink/conf/config.yaml; \
    sed -i 's# --add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED##g' /opt/flink/conf/config.yaml; \
    sed -i 's# --add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED##g' /opt/flink/conf/config.yaml; \
    sed -i 's# --add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED##g' /opt/flink/conf/config.yaml

# Security hardening: create non-root user and set ownership
RUN groupadd -r flink-user && useradd -r -g flink-user -d /opt/flink flink-user \
    && chown -R flink-user:flink-user /opt/flink

# Health check: verify Flink REST API is responsive
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
    CMD curl -sf http://localhost:8081/overview || exit 1

USER flink-user

