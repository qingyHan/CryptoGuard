ARG TARGETARCH

FROM scratch AS temurin-amd64
ADD --checksum=sha256:18f44fab9065217f3ba61d0eef8a7b5f3c3713aa7293001b0d4ac10ede3850f0 https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jre_x64_linux_hotspot_21.0.13.1_2.tar.gz /temurin-jre.tar.gz

FROM scratch AS temurin-arm64
ADD --checksum=sha256:52bc58323d9266538a6361a3cf8365fc1186dd9510d7f33f623681c4aabb7e72 https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jre_aarch64_linux_hotspot_21.0.13.1_2.tar.gz /temurin-jre.tar.gz

FROM temurin-${TARGETARCH} AS temurin

FROM scratch AS log4j-artifacts
ADD --checksum=sha256:95c05328baf62c783b34151df28a23416de871d5cc0170647a6513001f9c46b7 --chmod=0644 https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-1.2-api/2.25.6/log4j-1.2-api-2.25.6.jar /log4j/log4j-1.2-api-2.25.6.jar
ADD --checksum=sha256:601f1c52f6a0faf547917a70f488f7207cd18f201f3592b267bea42da7424a54 --chmod=0644 https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-api/2.25.6/log4j-api-2.25.6.jar /log4j/log4j-api-2.25.6.jar
ADD --checksum=sha256:743a2167087f215799e6db0473c2360a1cd9660392215f440ea7d599676970c8 --chmod=0644 https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-core/2.25.6/log4j-core-2.25.6.jar /log4j/log4j-core-2.25.6.jar
ADD --checksum=sha256:28829b6c472a93f14057c8d0176bacb52173f540932c5f151b83742e167399ed --chmod=0644 https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-slf4j-impl/2.25.6/log4j-slf4j-impl-2.25.6.jar /log4j/log4j-slf4j-impl-2.25.6.jar

FROM flink:2.0.2-scala_2.12-java21@sha256:732f6ac8d03ec559b150062006e159d14ccf4f9c2f5987d68d1a41c9a7ebe476 AS patched

# Flink 2.0.2 使用 SLF4J 1.7，保留对应的 Log4j 绑定和 1.2 兼容桥。
RUN set -eu; \
    set -- /opt/flink/lib/log4j-*.jar; \
    test "$#" -eq 4; \
    for component in api core 1.2-api slf4j-impl; do \
        test -f "/opt/flink/lib/log4j-$component-2.24.3.jar"; \
    done; \
    rm -- "$@"
COPY --from=log4j-artifacts /log4j/ /opt/flink/lib/

RUN set -eu; \
    printf '%s\n' \
      'deb [signed-by=/usr/share/keyrings/ubuntu-archive-keyring.gpg] https://snapshot.ubuntu.com/ubuntu/20261205T080000Z/ jammy main universe restricted multiverse' \
      'deb [signed-by=/usr/share/keyrings/ubuntu-archive-keyring.gpg] https://snapshot.ubuntu.com/ubuntu/20261205T080000Z/ jammy-security main universe restricted multiverse' \
      'deb [signed-by=/usr/share/keyrings/ubuntu-archive-keyring.gpg] https://snapshot.ubuntu.com/ubuntu/20261205T080000Z/ jammy-updates main universe restricted multiverse' \
      > /tmp/cryptoguard-jammy.list; \
    set -- -o Dir::Etc::sourcelist=/tmp/cryptoguard-jammy.list -o Dir::Etc::sourceparts=-; \
    apt-get "$@" -o APT::Update::Error-Mode=any update; \
    DEBIAN_FRONTEND=noninteractive apt-get "$@" -y --no-install-recommends \
      -o Dpkg::Options::=--force-confold upgrade; \
    DEBIAN_FRONTEND=noninteractive apt-get "$@" -y --no-install-recommends install jq; \
    dpkg --audit; \
    rm -f /tmp/cryptoguard-jammy.list; \
    rm -rf /var/lib/apt/lists/*

RUN --mount=from=temurin,source=/temurin-jre.tar.gz,target=/temurin-jre.tar.gz,readonly \
    set -eu; \
    test "$JAVA_HOME" = /opt/java/openjdk; \
    rm -rf -- /opt/java/openjdk; \
    install -d -m 0755 /opt/java/openjdk; \
    tar -xzf /temurin-jre.tar.gz -C /opt/java/openjdk --strip-components=1 --no-same-owner; \
    java -version; \
    test -r /opt/java/openjdk/lib/security/cacerts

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

# Keep the updated filesystem and omit superseded package and Log4j layers.
FROM scratch AS flink-runtime
COPY --from=patched / /
ENV PATH=/opt/flink/bin:/opt/java/openjdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
ENV JAVA_HOME=/opt/java/openjdk
ENV LANG=en_US.UTF-8
ENV LANGUAGE=en_US:en
ENV LC_ALL=en_US.UTF-8
ENV JAVA_VERSION=jdk-21.0.13.1+2
ENV FLINK_HOME=/opt/flink
LABEL org.opencontainers.image.version=22.04
EXPOSE 6123/tcp 8081/tcp
WORKDIR /opt/flink
USER flink-user
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 CMD curl -sf http://localhost:8081/overview || exit 1
ENTRYPOINT ["/docker-entrypoint.sh"]
CMD ["help"]
