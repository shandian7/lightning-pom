# syntax=docker/dockerfile:1

# ---------------------------------------------------------------------------
# Build stage
#
# The console's compiled assets are committed under
# next-control-plane/src/main/resources/static, so this stage needs a JDK and
# Maven only - no Node, pnpm or network access to the frontend toolchain.
# ---------------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-25 AS build

WORKDIR /src
COPY . .

# Only the control plane and the modules it depends on are built. Tests are
# skipped on purpose: the image is a delivery artifact, not a quality gate.
# The cache mount keeps the Maven repository between builds on the same host.
# tools/maven-settings.xml is the repository's own Aliyun proxy for Maven
# Central; drop `-s tools/maven-settings.xml` if your network reaches Central
# directly and the proxy is slower for you.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -ntp -s tools/maven-settings.xml -Pstandalone \
        -pl next-control-plane -am -Dmaven.test.skip=true package

# ---------------------------------------------------------------------------
# Runtime stage
# ---------------------------------------------------------------------------
FROM eclipse-temurin:25-jre

# curl backs the HEALTHCHECK below; the fixed uid/gid makes bind mounts
# predictable (chown the host directory to 10001:10001 if you use one).
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system --gid 10001 lightningpom \
 && useradd --system --uid 10001 --gid lightningpom \
        --home-dir /app --shell /usr/sbin/nologin lightningpom \
 && mkdir -p /app /data/logs /data/backups /data/spool \
 && chown -R lightningpom:lightningpom /app /data

WORKDIR /app

# The version is part of the file name; the glob keeps the Dockerfile stable
# across releases. Spring Boot's repackage goal is what makes this jar runnable.
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-control-plane/target/next-control-plane-*-exec.jar \
     /app/app.jar

# Every path the process writes to lives under /data, so one volume is enough.
ENV SERVER_PORT=18081 \
    LIGHTNINGPOM_DB=jdbc:sqlite:/data/lightningpom.db \
    LIGHTNINGPOM_LOG_FILE=/data/logs/lightningpom.log \
    LIGHTNINGPOM_SYSTEM_BACKUP_DIR=/data/backups \
    LIGHTNINGPOM_TRANSFER_SPOOL=/data/spool

USER lightningpom
EXPOSE 18081

# /actuator/health is anonymous by design and returns 200 once the app is up.
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=5 \
    CMD curl -fsS "http://127.0.0.1:${SERVER_PORT}/actuator/health" || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
