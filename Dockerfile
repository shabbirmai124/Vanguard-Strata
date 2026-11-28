FROM eclipse-temurin:21-jdk AS builder
WORKDIR /workspace

ARG ANDROID_CMDLINE_TOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
ENV ANDROID_HOME=/opt/android-sdk
ENV PATH="${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${PATH}"

RUN apt-get update && apt-get install -y --no-install-recommends curl unzip \
    && mkdir -p "${ANDROID_HOME}/cmdline-tools" \
    && curl -fsSL "${ANDROID_CMDLINE_TOOLS_URL}" -o /tmp/cmdline-tools.zip \
    && unzip -q /tmp/cmdline-tools.zip -d "${ANDROID_HOME}/cmdline-tools" \
    && mv "${ANDROID_HOME}/cmdline-tools/cmdline-tools" "${ANDROID_HOME}/cmdline-tools/latest" \
    && rm /tmp/cmdline-tools.zip \
    && yes | sdkmanager --licenses >/dev/null \
    && sdkmanager "platforms;android-36" >/dev/null \
    && rm -rf /var/lib/apt/lists/*

COPY gradle gradle
COPY gradlew gradle.properties settings.gradle.kts build.gradle.kts ./
COPY build-logic build-logic
COPY config config
COPY strata-contracts strata-contracts
COPY strata-engine-server strata-engine-server
COPY strata-terminal-client strata-terminal-client
COPY strata-android-app strata-android-app

RUN chmod +x gradlew && ./gradlew :strata-engine-server:installDist --no-daemon

FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /opt/vanguard-strata

RUN addgroup -S strata && adduser -S strata -G strata \
    && mkdir -p /var/lib/vanguard-strata/media \
    && chown -R strata:strata /opt/vanguard-strata /var/lib/vanguard-strata

COPY --from=builder /workspace/strata-engine-server/build/install/strata-engine-server /opt/vanguard-strata

USER strata
EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=5s --start-period=15s --retries=5 \
    CMD wget -q -O - http://127.0.0.1:8080/health/live || exit 1

ENTRYPOINT ["/opt/vanguard-strata/bin/strata-engine-server"]
