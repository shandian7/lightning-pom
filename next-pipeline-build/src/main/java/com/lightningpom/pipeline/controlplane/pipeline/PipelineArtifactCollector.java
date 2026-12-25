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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineSubPipelineResolver;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;

/**
 * The artifact face of a run: where a build's manifest becomes an index row, and how a child run's artifacts are
 * mapped and linked back to the parent.
 *
 * <p>It is separate from the executor because artifact handling is bookkeeping over files that already exist;
 * the executor decides when a stage is allowed to look at them. Keeping the two apart is what lets the artifact
 * rules be read without the scheduling state machine around them.
 */
final class PipelineArtifactCollector {

    private final PipelineArtifactStore artifacts;
    private final PipelineStageQueries stages;
    private final PipelineFiles files;
    private final BuildConfigStore buildConfigs;
    private final UnitOfWork unitOfWork;
    private final Clock clock;

    PipelineArtifactCollector(
            PipelineArtifactStore artifacts,
            PipelineStageQueries stages,
            PipelineFiles files,
            BuildConfigStore buildConfigs,
            UnitOfWork unitOfWork,
            Clock clock) {
        this.artifacts = artifacts;
        this.stages = stages;
        this.files = files;
        this.buildConfigs = buildConfigs;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
    }

    /** Records one build's manifest as the stage's artifact index, once. */
    void index(PipelineRun run, PipelineStageRun stage, BuildRun build) throws IOException {
        if (artifacts.artifacts(run.tenantId(), run.id()).stream()
                .anyMatch(index -> index.stageRunId().equals(stage.id()))) {
            return;
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        BuildConfig config = buildConfigs.find(tenant, build.configId()).orElseThrow();
        long bytes = 0;
        int count = 0;
        final String sha256;
        try (PipelineFiles.ManifestFile manifest = files.openManifest(
                files.runner(run.tenantId(), build.runnerId().value()),
                BuildArtifacts.manifestPath(build.configId().toString(), build.buildNo()))) {
            sha256 = manifest.sha256();
            try (BufferedReader reader = Files.newBufferedReader(manifest.path(), StandardCharsets.UTF_8)) {
                boolean sized = BuildArtifacts.isSizedHeader(reader.readLine());
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    BuildArtifact artifact = BuildArtifacts.parseEntry(line.trim(), sized);
                    count++;
                    // A v1 manifest has no byte counts; UNKNOWN_SIZE is -1 and must not make the total smaller.
                    bytes += Math.max(0, artifact.sizeBytes());
                }
            }
        }
        if (count < 1 || count > BuildArtifacts.MAX_ARTIFACTS) {
            throw new IllegalArgumentException("the artifact manifest names " + count + " artifacts; 1 to "
                    + BuildArtifacts.MAX_ARTIFACTS + " are accepted");
        }
        PipelineArtifactIndex index = new PipelineArtifactIndex(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                stage.id(),
                build.id(),
                build.configId(),
                build.buildNo(),
                build.runnerId().value(),
                "artifacts/" + BuildArtifacts.runDirectory(build.configId().toString(), build.buildNo()),
                BuildArtifacts.manifestPath(build.configId().toString(), build.buildNo()),
                sha256,
                count,
                bytes,
                clock.instant().plus(Duration.ofDays(config.retentionDays())),
                clock.instant());
        try {
            unitOfWork.run(() -> artifacts.createArtifact(index, run.fencingToken()));
        } catch (DataAccessException conflict) {
            if (artifacts.artifacts(run.tenantId(), run.id()).stream()
                    .anyMatch(existing -> existing.stageRunId().equals(stage.id()))) {
                return;
            }
            throw conflict;
        }
    }

    /** The parent-stage → artifact ids a child run's outputs map to, under the declared expression timeout. */
    Map<UUID, List<UUID>> mapped(PipelineStageSnapshot definition, PipelineRun child, Duration expressionTimeout) {
        ChildArtifacts childArtifacts = childArtifacts(child);
        Map<String, List<UUID>> mapped = PipelineSubPipelineResolver.artifacts(
                definition.orchestration().pipeline(), childArtifacts.byStage(), expressionTimeout);
        Map<UUID, List<UUID>> links = new HashMap<>();
        for (List<UUID> ids : mapped.values()) {
            for (UUID id : ids) {
                PipelineArtifactIndex artifact = childArtifacts.byId().get(id);
                if (artifact == null) {
                    throw new PipelineConditionInvalidException("mapped artifact does not belong to the child run");
                }
                links.computeIfAbsent(artifact.stageRunId(), _ -> new ArrayList<>())
                        .add(id);
            }
        }
        return links;
    }

    /** Writes the cross-tenant artifact links; the run link is the authorization the reader follows. */
    void linkCrossTenant(
            PipelineCrossTenantArtifactLinkStore links,
            UUID runLinkId,
            UUID childTenantId,
            UUID childRunId,
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            Map<UUID, List<UUID>> artifacts,
            Instant now) {
        for (Map.Entry<UUID, List<UUID>> entry : artifacts.entrySet()) {
            for (UUID artifactId : entry.getValue()) {
                links.link(new PipelineCrossTenantArtifactLink(
                        UUID.randomUUID(),
                        runLinkId,
                        parentTenantId,
                        parentRunId,
                        parentStageRunId,
                        childTenantId,
                        childRunId,
                        entry.getKey(),
                        artifactId,
                        now));
            }
        }
    }

    ChildArtifacts childArtifacts(PipelineRun child) {
        Map<UUID, String> stageKeys = new HashMap<>();
        for (PipelineStageRun stage : stages.stages(child.tenantId(), child.id())) {
            stageKeys.put(stage.id(), stage.stageKey());
        }
        Map<String, List<String>> byStage = new HashMap<>();
        Map<UUID, PipelineArtifactIndex> byId = new HashMap<>();
        for (PipelineArtifactIndex artifact : artifacts.artifacts(child.tenantId(), child.id())) {
            byId.put(artifact.id(), artifact);
            byStage.computeIfAbsent(stageKeys.getOrDefault(artifact.stageRunId(), ""), _ -> new ArrayList<>())
                    .add(artifact.id().toString());
        }
        return new ChildArtifacts(byStage, byId);
    }

    record ChildArtifacts(Map<String, List<String>> byStage, Map<UUID, PipelineArtifactIndex> byId) {}
}
