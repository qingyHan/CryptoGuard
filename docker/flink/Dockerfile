# Flink 2.0 官方镜像 - 原生支持Java 21
FROM flink:2.0.0-scala_2.12-java21

# 安装必要工具
USER root
RUN apt-get update && \
    apt-get install -y netcat-openbsd && \
    apt-get clean && \
    rm -rf /var/lib/apt/lists/*

# 设置Flink配置目录
ENV FLINK_CONF_DIR=/opt/flink/conf

# 验证Java版本
RUN java -version && echo "Flink 2.0 with Java 21 ready"

# 恢复Flink用户
USER flink

# 设置工作目录
WORKDIR /opt/flink
