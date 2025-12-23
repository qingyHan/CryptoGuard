# 使用Flink 1.19官方镜像（Java 17）作为基础镜像，然后升级到Java 21
FROM flink:1.19-scala_2.12-java17

# 安装Java 21 (Eclipse Temurin) 和必要工具
USER root
RUN apt-get update && \
    apt-get install -y wget curl netcat-openbsd && \
    wget -qO- https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.2%2B13/OpenJDK21U-jdk_x64_linux_hotspot_21.0.2_13.tar.gz | tar -xz -C /opt && \
    mv /opt/jdk-21.0.2+13 /opt/java21 && \
    apt-get clean && \
    rm -rf /var/lib/apt/lists/*

# 设置Java 21环境变量
ENV JAVA_HOME=/opt/java21
ENV PATH=$JAVA_HOME/bin:$PATH
ENV FLINK_CONF_DIR=/opt/flink/conf

# 添加Java 21模块打开参数以解决反射访问问题
ENV FLINK_ENV_JAVA_OPTS="--add-opens java.base/java.util=ALL-UNNAMED --add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.lang.invoke=ALL-UNNAMED --add-opens java.base/java.nio=ALL-UNNAMED --add-opens java.base/java.util.concurrent=ALL-UNNAMED --add-opens java.base/sun.nio.ch=ALL-UNNAMED"

# 验证Java版本
RUN java -version && echo "Java 21 installed successfully"

# 恢复Flink用户
USER flink

# 设置工作目录
WORKDIR /opt/flink
