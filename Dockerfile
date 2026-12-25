# syntax=docker/dockerfile:1
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0


# ---------------------------------------------------------------------------
# Build stage
#
# The split delivery builds eight Spring services plus the agent and runner.
# Tests are skipped on purpose: the image is a delivery artifact, not a quality
# gate. The cache mount keeps the Maven repository between builds on the same host.
# tools/maven-settings.xml is the repository's own Aliyun proxy for Maven
# Central; drop `-s tools/maven-settings.xml` if your network reaches Central
# directly and the proxy is slower for you.
# ---------------------------------------------------------------------------
FROM maven:3.10.2-eclipse-temurin-27@sha256:f290c21ed5f807f94c4d9cb4bfd7d73fa2be3b3905ee508130352935eea0e23f AS build

# standalone is the single-box delivery; pass --build-arg MAVEN_PROFILES=cluster for the
# cluster image, which puts the Nacos config client on every service classpath.
ARG MAVEN_PROFILES=standalone

WORKDIR /src
COPY . .

RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -ntp -s tools/maven-settings.xml -P${MAVEN_PROFILES} \
        -Dmaven.test.skip=true package

# ---------------------------------------------------------------------------
# Runtime stage
# ---------------------------------------------------------------------------
FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a

# curl backs the HEALTHCHECK below; the fixed uid/gid makes bind mounts
# predictable (chown the host directory to 10001:10001 if you use one). The base tag's Ubuntu
# packages lag the archive's security updates (libc6, passwd), so take the upgraded set of
# packages already installed in the image; the base digest itself stays pinned.
RUN apt-get update \
 && apt-get upgrade -y \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system --gid 10001 lightningpom \
 && useradd --system --uid 10001 --gid lightningpom \
        --home-dir /app --shell /usr/sbin/nologin lightningpom \
 && mkdir -p /app /data/logs /data/backups /data/spool \
 && chown -R lightningpom:lightningpom /app /data

WORKDIR /app

# One runnable jar per process. Each service names itself through
# LIGHTNINGPOM_SERVICE; the entrypoint picks the matching file, so the same image
# serves all ten processes instead of ten near-identical images.
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-access-gateway/target/next-access-gateway-*-exec.jar \
     /app/access-gateway.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-identity-access/target/next-identity-access-*-exec.jar \
     /app/identity-access.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-asset-operations/target/next-asset-operations-*-exec.jar \
     /app/asset-operations.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-pipeline-build/target/next-pipeline-build-*-exec.jar \
     /app/pipeline-build.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-aigc/target/next-aigc-*-exec.jar \
     /app/aigc.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-observability/target/next-observability-*-exec.jar \
     /app/observability.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-system-config/target/next-system-config-*-exec.jar \
     /app/system-config.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-audit-service/target/next-audit-service-*-exec.jar \
     /app/audit-service.jar
# Agent and runner are deliberately framework-free: they are built as thin jars whose manifest
# Class-Path names lib/*.jar, just as next-dist ships them. Runner's lib set is a superset of
# agent's (it adds next-agent.jar itself), so this one directory satisfies both manifests.
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-agent/target/next-agent-*.jar \
     /app/agent.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-runner/target/next-runner-*.jar \
     /app/runner.jar
COPY --chown=lightningpom:lightningpom \
     --from=build /src/next-runner/target/lib/ \
     /app/lib/

# Every path the process writes to lives under /data, so one volume is enough.
ENV SERVER_PORT=18081 \
    LIGHTNINGPOM_SERVICE=access-gateway \
    LIGHTNINGPOM_DB=jdbc:sqlite:/data/lightningpom.db \
    LIGHTNINGPOM_LOG_FILE=/data/logs/lightningpom.log \
    LIGHTNINGPOM_SYSTEM_BACKUP_DIR=/data/backups \
    LIGHTNINGPOM_TRANSFER_SPOOL=/data/spool

USER lightningpom
EXPOSE 18081 18082 18083 18084 18085 18086 18087 18088

# /actuator/health is anonymous by design and returns 200 once the app is up.
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=5 \
    CMD curl -fsS "http://127.0.0.1:${SERVER_PORT}/actuator/health" || exit 1

# The jar name is a deployment fact, not a build one: the same image starts any of
# the ten processes by setting LIGHTNINGPOM_SERVICE. Extra command arguments are
# forwarded so edge processes can pass their own switches (for example the runner's
# --allow-insecure-ws on a trusted single-box network).
ENTRYPOINT ["/bin/sh", "-c", "exec java -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError -jar \"/app/${LIGHTNINGPOM_SERVICE}.jar\" \"$@\"", "--"]
