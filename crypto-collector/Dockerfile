# Build from the Collector module after packaging the Spring Boot JAR.
FROM eclipse-temurin:21.0.13.1_2-jre-resolute@sha256:894c3a4a5504a844f6b51d2c6c4b15cff27b5a87641cb8d2d89c810a82782be2 AS collector-system

RUN apt-get -S 20261205T080000Z -o APT::Update::Error-Mode=any -o Acquire::Retries=2 update && \
    apt-get -S 20261205T080000Z -o Acquire::Retries=2 install -y --no-install-recommends --only-upgrade \
      openssl=3.5.5-1ubuntu3.8 \
      libssl3t64=3.5.5-1ubuntu3.8 \
      openssl-provider-legacy=3.5.5-1ubuntu3.8 \
      libblkid1=2.41.3-3ubuntu2.4 \
      libmount1=2.41.3-3ubuntu2.4 \
      libsmartcols1=2.41.3-3ubuntu2.4 \
      libuuid1=2.41.3-3ubuntu2.4 \
      mount=2.41.3-3ubuntu2.4 \
      util-linux=2.41.3-3ubuntu2.4 \
      bsdutils=1:2.41.3-3ubuntu2.4 \
      login=1:4.16.0-2+really2.41.3-3ubuntu2.4 && \
    rm -rf /var/lib/apt/lists/*

# Collector starts Java directly. Exclude the base image's unused supervisor
# from the delivered layers as well as from the visible filesystem.
RUN rm /usr/bin/pebble && \
    test -r /usr/share/zoneinfo/Asia/Shanghai && \
    ln -snf /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && \
    printf '%s\n' Asia/Shanghai > /etc/timezone

FROM scratch
COPY --from=collector-system / /

WORKDIR /app
RUN mkdir -p /app/logs && chown -R 1000:1000 /app

ENV JAVA_HOME=/opt/java/openjdk \
    PATH=/opt/java/openjdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    LANG=en_US.UTF-8 LANGUAGE=en_US:en LC_ALL=en_US.UTF-8 TZ=Asia/Shanghai \
    JAVA_OPTS="-Xms512m -Xmx1024m -XX:+UseG1GC -XX:MaxGCPauseMillis=200"

COPY --chown=1000:1000 target/crypto-collector-*.jar app.jar
RUN java -version >/dev/null 2>&1

USER 1000:1000

HEALTHCHECK --interval=30s --timeout=3s --start-period=40s --retries=3 \
    CMD bash -ec 'port=${MANAGEMENT_SERVER_PORT:-${SERVER_PORT:-8081}}; [[ "$port" =~ ^[0-9]{1,5}$ ]]; exec 3<>"/dev/tcp/127.0.0.1/$port"; printf "GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3; IFS= read -r status <&3; [[ "$status" == *" 200 "* ]]'

ARG BUILD_REVISION=unknown
LABEL org.opencontainers.image.revision=$BUILD_REVISION

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
