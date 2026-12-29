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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.ArtifactExpiredException;
import com.lightningpom.pipeline.core.pipeline.LogCursorInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineLogStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Detail, log and artifact reads; tenant-local by default and grant-scoped across tenants.
 *
 * <p>A cross-tenant read is a fact about the counterparty's tenant, so it is booked on the chain. The
 * booking happens inside a transaction: the recorder spends a sequence number and writes the head hash in
 * the same commit, so a failed read leaves the chain exactly as it was rather than advancing one number
 * without the hash that number promises.
 */
public final class ViewPipelineUseCase {

    public static final Action ACTION = Action.READ_PIPELINE_DETAILS;
    public static final String GRANT_READ = "pipeline.grant.read";
    private static final Set<PipelineStageKind> SHARED_LOG_KINDS = Set.of(
            PipelineStageKind.BUILD, PipelineStageKind.SCRIPT, PipelineStageKind.RELEASE, PipelineStageKind.NOTIFY);

    /**
     * The unit of work for the shapes that predate the transaction boundary: the append runs in the
     * caller's thread, with no transaction around it. The wired shape passes a real one, and that is the
     * shape the chain's integrity rests on - this fallback only keeps the older constructors usable.
     */
    private static final UnitOfWork NO_TRANSACTION = UnitOfWork.direct();

    private final PipelineRunQueries runs;
    private final PipelineStageQueries stages;
    private final PipelineArtifactStore artifacts;
    private final PipelineLogStore logs;
    private final PipelineCrossTenantAccess access;

    public ViewPipelineUseCase(
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineArtifactStore artifacts,
            PipelineLogStore logs) {
        this(
                runs,
                stages,
                artifacts,
                logs,
                null,
                PipelineFeatures.disabled(),
                null,
                Clock.systemUTC(),
                null,
                NO_TRANSACTION);
    }

    public ViewPipelineUseCase(
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineArtifactStore artifacts,
            PipelineLogStore logs,
            PipelineGrantStore grants,
            PipelineFeatures features,
            AuditRecorder audit,
            Clock clock) {
        this(runs, stages, artifacts, logs, grants, features, audit, clock, null, NO_TRANSACTION);
    }

    public ViewPipelineUseCase(
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineArtifactStore artifacts,
            PipelineLogStore logs,
            PipelineGrantStore grants,
            PipelineFeatures features,
            AuditRecorder audit,
            Clock clock,
            PipelineCrossTenantRunLinkStore crossTenantRuns) {
        this(runs, stages, artifacts, logs, grants, features, audit, clock, crossTenantRuns, NO_TRANSACTION);
    }

    /** The wired shape: the grant read is booked on the chain inside a transaction. */
    public ViewPipelineUseCase(
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineArtifactStore artifacts,
            PipelineLogStore logs,
            PipelineGrantStore grants,
            PipelineFeatures features,
            AuditRecorder audit,
            Clock clock,
            PipelineCrossTenantRunLinkStore crossTenantRuns,
            UnitOfWork unitOfWork) {
        this.runs = runs;
        this.stages = stages;
        this.artifacts = artifacts;
        this.logs = logs;
        this.access = new PipelineCrossTenantAccess(runs, grants, crossTenantRuns, features, audit, clock, unitOfWork);
    }

    public RunAccess runAccess(Principal caller, TenantId tenant, UUID runId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        PipelineRun local = runs.findRun(tenant.value(), runId).orElse(null);
        if (local != null) {
            return new RunAccess(local, false, true);
        }
        PipelineRun run = runs.findRunGlobally(runId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run " + runId + " not found"));
        PipelineGrant grant;
        try {
            grant = access.authorizeCrossTenant(caller, run, PipelineGrant.Scope.READ_STATUS);
        } catch (PipelineNotFoundException noChainGrant) {
            PipelineCrossTenantRunLink childLink = access.childLink(caller, run);
            if (childLink == null) {
                throw noChainGrant;
            }
            access.authorizeChildGrant(caller, childLink, PipelineGrant.Scope.READ_STATUS);
            boolean outputs = access.childGrantAllows(caller, childLink, PipelineGrant.Scope.READ_OUTPUT);
            return new RunAccess(run, true, outputs);
        }
        boolean outputs = grant.scopes().contains(PipelineGrant.Scope.READ_OUTPUT)
                || access.hasCrossTenantScope(caller, run, PipelineGrant.Scope.READ_OUTPUT);
        return new RunAccess(run, true, outputs);
    }

    public PipelineRun run(Principal caller, TenantId tenant, UUID runId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return requireLocalRun(tenant, runId);
    }

    public List<PipelineStageRun> stages(Principal caller, TenantId tenant, UUID runId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireLocalRun(tenant, runId);
        return stages.stages(tenant.value(), runId);
    }

    public LogRead logs(Principal caller, TenantId tenant, UUID runId, UUID stageRunId, long afterSeq, int limit) {
        return logs(caller, tenant, runId, stageRunId, null, afterSeq, limit);
    }

    public LogRead logs(
            Principal caller, TenantId tenant, UUID runId, UUID stageRunId, Integer attempt, long afterSeq, int limit) {
        PipelineRun run = resolveForScope(caller, tenant, runId, PipelineGrant.Scope.READ_LOG);
        UUID ownerTenant = run.tenantId();
        PipelineStageRun stage = requireVisibleStage(ownerTenant, tenant, runId, stageRunId);
        boolean crossTenant = !ownerTenant.equals(tenant.value());
        LogSelection selection = selectLogStage(stage, attempt);
        if (selection.logStage() == null) {
            requireCursor(stage, afterSeq, limit);
            return new LogRead(List.of(), afterSeq, stage.isTerminal(), stage.logTruncated(), crossTenant);
        }
        PipelineStageRun logStage = selection.logStage();
        requireCursor(logStage, afterSeq, limit);
        List<PipelineStageLogChunk> chunks = logs.logs(
                ownerTenant,
                logStage.id(),
                selection.attempt() == null ? Integer.valueOf(logStage.currentAttempt()) : selection.attempt(),
                afterSeq,
                limit + 1);
        boolean more = chunks.size() > limit;
        List<PipelineStageLogChunk> page = more ? chunks.subList(0, limit) : chunks;
        long next = page.isEmpty() ? afterSeq : page.getLast().seqEnd() + 1;
        return new LogRead(page, next, logStage.isTerminal() && !more, logStage.logTruncated(), crossTenant);
    }

    private record LogSelection(PipelineStageRun logStage, Integer attempt) {}

    private PipelineStageRun requireVisibleStage(UUID ownerTenant, TenantId tenant, UUID runId, UUID stageRunId) {
        PipelineStageRun stage = stages.findStage(ownerTenant, stageRunId)
                .filter(found -> found.runId().equals(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline stage " + stageRunId + " not found"));
        if (!ownerTenant.equals(tenant.value())
                && !SHARED_LOG_KINDS.contains(stages.stageSnapshot(ownerTenant, runId, stage.stageKey())
                        .kind())) {
            throw new PipelineNotFoundException("pipeline stage " + stageRunId + " not found");
        }
        return stage;
    }

    private LogSelection selectLogStage(PipelineStageRun stage, Integer attempt) {
        if (stage.rowRole() == PipelineStageRowRole.AGGREGATE) {
            int requestedAttempt = attempt == null ? stage.currentAttempt() : attempt;
            PipelineStageRun logStage = stages.stages(stage.tenantId(), stage.runId()).stream()
                    .filter(found -> found.rowRole() == PipelineStageRowRole.ATTEMPT
                            && stage.id().equals(found.aggregateStageRunId())
                            && found.currentAttempt() == requestedAttempt)
                    .findFirst()
                    .orElse(null);
            if (logStage == null && attempt != null) {
                throw new PipelineNotFoundException("pipeline stage attempt " + requestedAttempt + " not found");
            }
            return new LogSelection(logStage, requestedAttempt);
        }
        if (attempt != null && !attempt.equals(stage.currentAttempt())) {
            throw new PipelineNotFoundException("pipeline stage attempt " + attempt + " not found");
        }
        return new LogSelection(stage, attempt);
    }

    private static void requireCursor(PipelineStageRun stage, long afterSeq, int limit) {
        if (afterSeq < 1 || afterSeq > stage.logCursor() || limit < 1 || limit > 1000) {
            throw new LogCursorInvalidException("log cursor or limit is invalid");
        }
    }

    public List<PipelineArtifactIndex> artifacts(Principal caller, TenantId tenant, UUID runId, Instant now) {
        return artifacts(caller, tenant, runId, null, null, now);
    }

    public List<PipelineArtifactIndex> artifacts(
            Principal caller, TenantId tenant, UUID runId, UUID stageRunId, Integer attempt, Instant now) {
        PipelineRun run = resolveForScope(caller, tenant, runId, PipelineGrant.Scope.READ_ARTIFACT);
        UUID ownerTenant = run.tenantId();
        if (stageRunId == null) {
            return artifacts.artifactsForStage(ownerTenant, runId, null, attempt);
        }
        PipelineStageRun stage = stages.findStage(ownerTenant, stageRunId)
                .filter(found -> found.runId().equals(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline stage " + stageRunId + " not found"));
        if (stage.rowRole() != PipelineStageRowRole.AGGREGATE) {
            if (attempt != null && !attempt.equals(stage.currentAttempt())) {
                return List.of();
            }
            return artifacts.artifactsForStage(ownerTenant, runId, stage.id(), attempt);
        }
        List<PipelineStageRun> attempts = stages.stages(ownerTenant, runId).stream()
                .filter(found -> found.rowRole() == PipelineStageRowRole.ATTEMPT
                        && stage.id().equals(found.aggregateStageRunId())
                        && (attempt == null || attempt.equals(found.currentAttempt())))
                .toList();
        Map<UUID, PipelineArtifactIndex> found = new LinkedHashMap<>();
        for (PipelineStageRun item : attempts) {
            for (PipelineArtifactIndex artifact :
                    artifacts.artifactsForStage(ownerTenant, runId, item.id(), item.currentAttempt())) {
                found.put(artifact.id(), artifact);
            }
        }
        return found.values().stream()
                .sorted(Comparator.comparing(PipelineArtifactIndex::createdAt).thenComparing(PipelineArtifactIndex::id))
                .toList();
    }

    public PipelineArtifactIndex artifact(Principal caller, TenantId tenant, UUID runId, UUID artifactId, Instant now) {
        PipelineRun run = resolveForScope(caller, tenant, runId, PipelineGrant.Scope.READ_ARTIFACT);
        PipelineArtifactIndex artifact = artifacts
                .artifact(run.tenantId(), artifactId)
                .filter(found -> found.runId().equals(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline artifact " + artifactId + " not found"));
        if (artifact.statusAt(now) == PipelineArtifactStatus.EXPIRED) {
            throw new ArtifactExpiredException("pipeline artifact has expired");
        }
        return artifact;
    }

    private PipelineRun resolveForScope(Principal caller, TenantId tenant, UUID runId, PipelineGrant.Scope scope) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        PipelineRun local = runs.findRun(tenant.value(), runId).orElse(null);
        if (local != null) {
            return local;
        }
        PipelineRun run = runs.findRunGlobally(runId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run " + runId + " not found"));
        access.authorizeCrossTenant(caller, run, scope);
        return run;
    }

    public List<ChildLinkAccess> crossTenantChildren(Principal caller, TenantId tenant, UUID parentRunId) {
        return access.crossTenantChildren(caller, tenant, parentRunId);
    }

    private PipelineRun requireLocalRun(TenantId tenant, UUID runId) {
        return runs.findRun(tenant.value(), runId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run " + runId + " not found"));
    }

    public record RunAccess(PipelineRun run, boolean crossTenant, boolean outputsAllowed) {}

    public record ChildLinkAccess(
            UUID parentStageRunId,
            UUID childTenantId,
            UUID childRunId,
            UUID childDefinitionId,
            boolean readable,
            PipelineCrossTenantRunLink.State linkState) {}

    public record LogRead(
            List<PipelineStageLogChunk> chunks, long nextSeq, boolean done, boolean truncated, boolean crossTenant) {
        public LogRead {
            chunks = List.copyOf(chunks);
        }

        public LogRead(List<PipelineStageLogChunk> chunks, long nextSeq, boolean done, boolean truncated) {
            this(chunks, nextSeq, done, truncated, false);
        }
    }
}
