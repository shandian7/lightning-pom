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

# BOOT-INF/layers.idx splits each executable service jar into dependencies,
# snapshot-dependencies, spring-boot-loader and application. Extract them now with Boot 4's
# tools jarmode (the old layertools jarmode is gone) so the runtime stage can copy the
# library layers before the application layer: a first-party code change then reuses the
# cached dependency layers and only replaces the small application layer.
RUN set -eu; mkdir -p /layers; \
    for service in access-gateway identity-access asset-operations pipeline-build aigc \
                   observability system-config audit-service; do \
        jar="$(find "/src/next-${service}/target" -maxdepth 1 -name "next-${service}-*-exec.jar" -print -quit)"; \
        if [ -z "$jar" ]; then echo "no executable jar for ${service}" >&2; exit 1; fi; \
        java -Djarmode=tools -jar "$jar" extract --layers --destination "/layers/${service}"; \
        app="$(find "/layers/${service}/application" -maxdepth 1 -name '*.jar' -print -quit)"; \
        mv "$app" "/layers/${service}/application/${service}.jar"; \
    done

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

# One layered service directory per process, with the dependency layer first so a rebuild
# after a first-party code change reuses the cached libraries for every service above the
# changed layer. The layers merge into one directory: the extracted application jar's
# Class-Path stays relative (lib/...), so dependencies/lib and application/lib need to sit
# side by side. Each service names itself through LIGHTNINGPOM_SERVICE; the entrypoint
# picks the matching directory, so the same image serves all ten processes instead of ten
# near-identical images.
COPY --chown=lightningpom:lightningpom --from=build /layers/access-gateway/dependencies/ /app/access-gateway/
COPY --chown=lightningpom:lightningpom --from=build /layers/access-gateway/snapshot-dependencies/ /app/access-gateway/
COPY --chown=lightningpom:lightningpom --from=build /layers/access-gateway/spring-boot-loader/ /app/access-gateway/
COPY --chown=lightningpom:lightningpom --from=build /layers/access-gateway/application/ /app/access-gateway/
COPY --chown=lightningpom:lightningpom --from=build /layers/identity-access/dependencies/ /app/identity-access/
COPY --chown=lightningpom:lightningpom --from=build /layers/identity-access/snapshot-dependencies/ /app/identity-access/
COPY --chown=lightningpom:lightningpom --from=build /layers/identity-access/spring-boot-loader/ /app/identity-access/
COPY --chown=lightningpom:lightningpom --from=build /layers/identity-access/application/ /app/identity-access/
COPY --chown=lightningpom:lightningpom --from=build /layers/asset-operations/dependencies/ /app/asset-operations/
COPY --chown=lightningpom:lightningpom --from=build /layers/asset-operations/snapshot-dependencies/ /app/asset-operations/
COPY --chown=lightningpom:lightningpom --from=build /layers/asset-operations/spring-boot-loader/ /app/asset-operations/
COPY --chown=lightningpom:lightningpom --from=build /layers/asset-operations/application/ /app/asset-operations/
COPY --chown=lightningpom:lightningpom --from=build /layers/pipeline-build/dependencies/ /app/pipeline-build/
COPY --chown=lightningpom:lightningpom --from=build /layers/pipeline-build/snapshot-dependencies/ /app/pipeline-build/
COPY --chown=lightningpom:lightningpom --from=build /layers/pipeline-build/spring-boot-loader/ /app/pipeline-build/
COPY --chown=lightningpom:lightningpom --from=build /layers/pipeline-build/application/ /app/pipeline-build/
COPY --chown=lightningpom:lightningpom --from=build /layers/aigc/dependencies/ /app/aigc/
COPY --chown=lightningpom:lightningpom --from=build /layers/aigc/snapshot-dependencies/ /app/aigc/
COPY --chown=lightningpom:lightningpom --from=build /layers/aigc/spring-boot-loader/ /app/aigc/
COPY --chown=lightningpom:lightningpom --from=build /layers/aigc/application/ /app/aigc/
COPY --chown=lightningpom:lightningpom --from=build /layers/observability/dependencies/ /app/observability/
COPY --chown=lightningpom:lightningpom --from=build /layers/observability/snapshot-dependencies/ /app/observability/
COPY --chown=lightningpom:lightningpom --from=build /layers/observability/spring-boot-loader/ /app/observability/
COPY --chown=lightningpom:lightningpom --from=build /layers/observability/application/ /app/observability/
COPY --chown=lightningpom:lightningpom --from=build /layers/system-config/dependencies/ /app/system-config/
COPY --chown=lightningpom:lightningpom --from=build /layers/system-config/snapshot-dependencies/ /app/system-config/
COPY --chown=lightningpom:lightningpom --from=build /layers/system-config/spring-boot-loader/ /app/system-config/
COPY --chown=lightningpom:lightningpom --from=build /layers/system-config/application/ /app/system-config/
COPY --chown=lightningpom:lightningpom --from=build /layers/audit-service/dependencies/ /app/audit-service/
COPY --chown=lightningpom:lightningpom --from=build /layers/audit-service/snapshot-dependencies/ /app/audit-service/
COPY --chown=lightningpom:lightningpom --from=build /layers/audit-service/spring-boot-loader/ /app/audit-service/
COPY --chown=lightningpom:lightningpom --from=build /layers/audit-service/application/ /app/audit-service/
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

# The service name is a deployment fact, not a build one: the same image starts any of
# the ten processes by setting LIGHTNINGPOM_SERVICE. The eight control-plane services run
# from their layered directory; agent and runner stay thin jars under /app. Extra command
# arguments are forwarded so edge processes can pass their own switches (for example the
# runner's --allow-insecure-ws on a trusted single-box network).
ENTRYPOINT ["/bin/sh", "-c", "svc=\"$LIGHTNINGPOM_SERVICE\"; if [ -f \"/app/$svc/$svc.jar\" ]; then jar=\"/app/$svc/$svc.jar\"; else jar=\"/app/$svc.jar\"; fi; exec java -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError -jar \"$jar\" \"$@\"", "--"]
