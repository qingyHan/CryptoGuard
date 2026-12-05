# 使用预构建的 JAR 文件
FROM eclipse-temurin:21-jre-alpine

# 设置时区
RUN apk add --no-cache tzdata && \
    cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && \
    echo "Asia/Shanghai" > /etc/timezone && \
    apk del tzdata

# 创建应用目录
WORKDIR /app

# 创建非root用户 + 提前建好日志目录（logback 的 FILE appender 期望 /app/logs 存在）
RUN addgroup -S appgroup && adduser -S appuser -G appgroup && \
    mkdir -p /app/logs && \
    chown -R appuser:appgroup /app

# 复制已构建的 FAT JAR 包（使用通配符避免版本硬编码）
COPY --chown=appuser:appgroup target/crypto-collector-*.jar app.jar
USER appuser

# 暴露端口（可选，collector不需要暴露端口）
# EXPOSE 8081

# 设置JVM参数
ENV JAVA_OPTS="-Xms512m -Xmx1024m -XX:+UseG1GC -XX:MaxGCPauseMillis=200"

# 使用与 Kubernetes 探针相同的 Actuator 路径。
HEALTHCHECK --interval=30s --timeout=3s --start-period=40s --retries=3 \
    CMD wget -q --spider "http://127.0.0.1:${MANAGEMENT_SERVER_PORT:-${SERVER_PORT:-8081}}/actuator/health" || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
