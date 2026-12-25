/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One BUILD artifact root; files remain described by the runner's manifest.txt.
 *
 * <p>The 16 flat components are grouped into identity, manifest and retention; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineArtifactIndex(ArtifactIdentity identity, ArtifactManifest manifest, ArtifactRetention retention) {

    public PipelineArtifactIndex {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(retention, "retention");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenantId(), "tenantId");
        Objects.requireNonNull(identity.runId(), "runId");
        Objects.requireNonNull(identity.stageRunId(), "stageRunId");
        Objects.requireNonNull(identity.buildRunId(), "buildRunId");
        Objects.requireNonNull(identity.configId(), "configId");
        Objects.requireNonNull(identity.runnerId(), "runnerId");
        Objects.requireNonNull(manifest.artifactRoot(), "artifactRoot");
        Objects.requireNonNull(manifest.manifestPath(), "manifestPath");
        Objects.requireNonNull(manifest.manifestSha256(), "manifestSha256");
        Objects.requireNonNull(retention.createdAt(), "createdAt");
        if (identity.attempt() < 1) {
            throw new IllegalArgumentException("artifact attempt must be positive");
        }
    }

    public PipelineArtifactIndex(
            UUID id,
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            UUID buildRunId,
            UUID configId,
            long buildNo,
            UUID runnerId,
            String artifactRoot,
            String manifestPath,
            String manifestSha256,
            int fileCount,
            long totalBytes,
            Instant expiresAt,
            Instant createdAt) {
        this(
                id,
                tenantId,
                runId,
                stageRunId,
                buildRunId,
                configId,
                buildNo,
                runnerId,
                artifactRoot,
                manifestPath,
                manifestSha256,
                fileCount,
                totalBytes,
                expiresAt,
                createdAt,
                1);
    }

    public PipelineArtifactIndex(
            UUID id,
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            UUID buildRunId,
            UUID configId,
            long buildNo,
            UUID runnerId,
            String artifactRoot,
            String manifestPath,
            String manifestSha256,
            int fileCount,
            long totalBytes,
            Instant expiresAt,
            Instant createdAt,
            int attempt) {
        this(
                new ArtifactIdentity(id, tenantId, runId, stageRunId, buildRunId, configId, buildNo, runnerId, attempt),
                new ArtifactManifest(artifactRoot, manifestPath, manifestSha256, fileCount, totalBytes),
                new ArtifactRetention(expiresAt, createdAt));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID tenantId() {
        return identity.tenantId();
    }

    public UUID runId() {
        return identity.runId();
    }

    public UUID stageRunId() {
        return identity.stageRunId();
    }

    public UUID buildRunId() {
        return identity.buildRunId();
    }

    public UUID configId() {
        return identity.configId();
    }

    public long buildNo() {
        return identity.buildNo();
    }

    public UUID runnerId() {
        return identity.runnerId();
    }

    public int attempt() {
        return identity.attempt();
    }

    public String artifactRoot() {
        return manifest.artifactRoot();
    }

    public String manifestPath() {
        return manifest.manifestPath();
    }

    public String manifestSha256() {
        return manifest.manifestSha256();
    }

    public int fileCount() {
        return manifest.fileCount();
    }

    public long totalBytes() {
        return manifest.totalBytes();
    }

    public Instant expiresAt() {
        return retention.expiresAt();
    }

    public Instant createdAt() {
        return retention.createdAt();
    }

    public PipelineArtifactStatus statusAt(Instant now) {
        return retention.expiresAt() != null && !now.isBefore(retention.expiresAt())
                ? PipelineArtifactStatus.EXPIRED
                : PipelineArtifactStatus.AVAILABLE;
    }
}
