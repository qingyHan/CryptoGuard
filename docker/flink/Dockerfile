FROM flink:2.0.0-scala_2.12-java21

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

