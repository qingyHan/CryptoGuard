# Build from the repository root after the API FAT JAR has been produced.
# The default/final target is intentionally Java-only. Model training is an
# explicit opt-in target so the online API does not download Python/NVIDIA
# packages when CRYPTO_MODEL_TRAINING_ENABLED=false.
ARG BUILD_REVISION=unknown

FROM eclipse-temurin:21.0.13.1_2-jre-resolute@sha256:894c3a4a5504a844f6b51d2c6c4b15cff27b5a87641cb8d2d89c810a82782be2 AS java-runtime

FROM python:3.12.16-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64 AS model-training-runtime

COPY --from=java-runtime /opt/java/openjdk /opt/java/openjdk
COPY tools/model/requirements-runtime.lock /tmp/model-requirements.lock
RUN python3 -m pip install --no-cache-dir --require-hashes --only-binary=:all: \
        --requirement /tmp/model-requirements.lock && \
    python3 -m pip check

RUN apt-get update && \
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
        ca-certificates \
        libgomp1 \
        libstdc++6 \
        tzdata \
        wget && \
    ln -snf /usr/share/zoneinfo/Asia/Shanghai /etc/localtime && \
    echo "Asia/Shanghai" > /etc/timezone && \
    rm -rf /var/lib/apt/lists/*

WORKDIR /app

RUN groupadd --system --gid 1000 appgroup && \
    useradd --system --uid 1000 --gid appgroup --home-dir /app --shell /usr/sbin/nologin appuser && \
    mkdir -p /app/logs /app/tools/model /app/var/model-training && \
    chown -R appuser:appgroup /app

ENV JAVA_HOME=/opt/java/openjdk \
    PATH="/opt/java/openjdk/bin:${PATH}" \
    CRYPTO_MODEL_TRAINING_ENABLED=false \
    CRYPTO_MODEL_TRAINING_PYTHON_EXECUTABLE=/usr/local/bin/python3 \
    CRYPTO_MODEL_TRAINING_ARTIFACT_ROOT=var/model-training \
    JAVA_OPTS="-Xms512m -Xmx1280m -XX:+UseG1GC -XX:MaxGCPauseMillis=200"

COPY --chown=appuser:appgroup crypto-api-service/target/crypto-api-service-*.jar app.jar
COPY --chown=appuser:appgroup tools/model/train_signal_model.py tools/model/generate_signal_model.py /app/tools/model/
COPY --chown=appuser:appgroup tools/model/requirements-runtime.lock /app/tools/model/

RUN java -version >/dev/null 2>&1 && \
    python3 /app/tools/model/train_signal_model.py --help >/dev/null

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
    CMD wget -q --spider http://localhost:8080/actuator/health || exit 1

ARG BUILD_REVISION
LABEL org.opencontainers.image.revision=$BUILD_REVISION

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]


FROM java-runtime AS api-system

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

# The API starts Java directly. Exclude the base image's unused supervisor
# from the delivered layers as well as from the visible filesystem.
RUN rm /usr/bin/pebble

FROM scratch AS api-runtime
COPY --from=api-system / /

WORKDIR /app

# The Temurin runtime already reserves uid/gid 1000. Use that numeric identity
# directly so the image and Kubernetes runAsUser contract stay aligned.
RUN mkdir -p /app/logs /app/var/model-training && \
    chown -R 1000:1000 /app

ENV JAVA_HOME=/opt/java/openjdk \
    PATH=/opt/java/openjdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    LANG=en_US.UTF-8 LANGUAGE=en_US:en LC_ALL=en_US.UTF-8 TZ=UTC \
    CRYPTO_MODEL_TRAINING_ENABLED=false \
    CRYPTO_MODEL_TRAINING_ARTIFACT_ROOT=var/model-training \
    JAVA_OPTS="-Xms512m -Xmx1280m -XX:+UseG1GC -XX:MaxGCPauseMillis=200"

COPY --chown=1000:1000 crypto-api-service/target/crypto-api-service-*.jar app.jar
RUN java -version >/dev/null 2>&1

USER 1000:1000

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
    CMD bash -ec 'exec 3<>/dev/tcp/127.0.0.1/8080; printf "GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3; IFS= read -r status <&3; [[ "$status" == *" 200 "* ]]'

ARG BUILD_REVISION
LABEL org.opencontainers.image.revision=$BUILD_REVISION

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
