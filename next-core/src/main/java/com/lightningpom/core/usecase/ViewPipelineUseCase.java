package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.ArtifactExpiredException;
import com.lightningpom.core.pipeline.LogCursorInvalidException;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineArtifactStatus;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Detail, log and artifact reads; all require the detail permission and enforce tenant plus run ownership. */
public final class ViewPipelineUseCase {

    public static final Action ACTION = Action.READ_PIPELINE_DETAILS;

    private final PipelineStore store;

    public ViewPipelineUseCase(PipelineStore store) {
        this.store = store;
    }

    public PipelineRun run(Principal caller, TenantId tenant, UUID runId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return requireRun(tenant, runId);
    }

    public List<PipelineStageRun> stages(Principal caller, TenantId tenant, UUID runId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireRun(tenant, runId);
        return store.stages(tenant.value(), runId);
    }

    public LogRead logs(Principal caller, TenantId tenant, UUID runId, UUID stageRunId, long afterSeq, int limit) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireRun(tenant, runId);
        PipelineStageRun stage = store.findStage(tenant.value(), stageRunId)
                .filter(found -> found.runId().equals(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline stage " + stageRunId + " not found"));
        if (afterSeq < 1 || afterSeq > stage.logCursor() || limit < 1 || limit > 1000) {
            throw new LogCursorInvalidException("log cursor or limit is invalid");
        }
        List<PipelineStageLogChunk> chunks = store.logs(tenant.value(), stageRunId, afterSeq, limit + 1);
        boolean more = chunks.size() > limit;
        List<PipelineStageLogChunk> page = more ? chunks.subList(0, limit) : chunks;
        long next = page.isEmpty() ? afterSeq : page.get(page.size() - 1).seqEnd() + 1;
        return new LogRead(page, next, stage.isTerminal() && !more, stage.logTruncated());
    }

    public List<PipelineArtifactIndex> artifacts(Principal caller, TenantId tenant, UUID runId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireRun(tenant, runId);
        return store.artifacts(tenant.value(), runId);
    }

    public PipelineArtifactIndex artifact(Principal caller, TenantId tenant, UUID runId, UUID artifactId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireRun(tenant, runId);
        PipelineArtifactIndex artifact = store.artifact(tenant.value(), artifactId)
                .filter(found -> found.runId().equals(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline artifact " + artifactId + " not found"));
        if (artifact.statusAt(now) == PipelineArtifactStatus.EXPIRED) {
            throw new ArtifactExpiredException("pipeline artifact has expired");
        }
        return artifact;
    }

    private PipelineRun requireRun(TenantId tenant, UUID runId) {
        return store.findRun(tenant.value(), runId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run " + runId + " not found"));
    }

    public record LogRead(List<PipelineStageLogChunk> chunks, long nextSeq, boolean done, boolean truncated) {
        public LogRead {
            chunks = List.copyOf(chunks);
        }
    }
}
