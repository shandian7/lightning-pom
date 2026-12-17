package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.ArtifactExpiredException;
import com.lightningpom.core.pipeline.LogCursorInvalidException;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineArtifactStatus;
import com.lightningpom.core.pipeline.PipelineArtifactStore;
import com.lightningpom.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineGrantValidator;
import com.lightningpom.core.pipeline.PipelineLogStore;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunQueries;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.core.pipeline.PipelineStageQueries;
import com.lightningpom.core.pipeline.PipelineStageRowRole;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
    private final PipelineGrantStore grants;
    private final PipelineCrossTenantRunLinkStore crossTenantRuns;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final Clock clock;
    private final UnitOfWork unitOfWork;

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
        this.grants = grants;
        this.crossTenantRuns = crossTenantRuns;
        this.features = features;
        this.audit = audit;
        this.clock = clock;
        this.unitOfWork = unitOfWork;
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
            grant = authorizeCrossTenant(caller, run, PipelineGrant.Scope.READ_STATUS);
        } catch (PipelineNotFoundException noChainGrant) {
            PipelineCrossTenantRunLink childLink = childLink(caller, run);
            if (childLink == null) {
                throw noChainGrant;
            }
            authorizeChildGrant(caller, childLink, PipelineGrant.Scope.READ_STATUS);
            boolean outputs = childGrantAllows(caller, childLink, PipelineGrant.Scope.READ_OUTPUT);
            return new RunAccess(run, true, outputs);
        }
        boolean outputs = grant.scopes().contains(PipelineGrant.Scope.READ_OUTPUT)
                || hasCrossTenantScope(caller, run, PipelineGrant.Scope.READ_OUTPUT);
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
        PipelineStageRun stage = stages.findStage(ownerTenant, stageRunId)
                .filter(found -> found.runId().equals(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline stage " + stageRunId + " not found"));
        boolean crossTenant = !ownerTenant.equals(tenant.value());
        if (crossTenant
                && !SHARED_LOG_KINDS.contains(stages.stageSnapshot(ownerTenant, runId, stage.stageKey())
                        .kind())) {
            throw new PipelineNotFoundException("pipeline stage " + stageRunId + " not found");
        }
        PipelineStageRun logStage = stage;
        Integer selectedAttempt = attempt;
        if (stage.rowRole() == PipelineStageRowRole.AGGREGATE) {
            int requestedAttempt = selectedAttempt == null ? stage.currentAttempt() : selectedAttempt;
            logStage = stages.stages(ownerTenant, runId).stream()
                    .filter(found -> found.rowRole() == PipelineStageRowRole.ATTEMPT
                            && stage.id().equals(found.aggregateStageRunId())
                            && found.currentAttempt() == requestedAttempt)
                    .findFirst()
                    .orElse(null);
            if (logStage == null) {
                if (selectedAttempt != null) {
                    throw new PipelineNotFoundException("pipeline stage attempt " + requestedAttempt + " not found");
                }
                if (afterSeq < 1 || afterSeq > stage.logCursor() || limit < 1 || limit > 1000) {
                    throw new LogCursorInvalidException("log cursor or limit is invalid");
                }
                return new LogRead(List.of(), afterSeq, stage.isTerminal(), stage.logTruncated(), crossTenant);
            }
            selectedAttempt = requestedAttempt;
        } else if (selectedAttempt != null && !selectedAttempt.equals(stage.currentAttempt())) {
            throw new PipelineNotFoundException("pipeline stage attempt " + selectedAttempt + " not found");
        }
        if (afterSeq < 1 || afterSeq > logStage.logCursor() || limit < 1 || limit > 1000) {
            throw new LogCursorInvalidException("log cursor or limit is invalid");
        }
        List<PipelineStageLogChunk> chunks = logs.logs(
                ownerTenant,
                logStage.id(),
                selectedAttempt == null ? logStage.currentAttempt() : selectedAttempt,
                afterSeq,
                limit + 1);
        boolean more = chunks.size() > limit;
        List<PipelineStageLogChunk> page = more ? chunks.subList(0, limit) : chunks;
        long next = page.isEmpty() ? afterSeq : page.getLast().seqEnd() + 1;
        return new LogRead(page, next, logStage.isTerminal() && !more, logStage.logTruncated(), crossTenant);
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
        authorizeCrossTenant(caller, run, scope);
        return run;
    }

    private boolean hasCrossTenantScope(Principal caller, PipelineRun run, PipelineGrant.Scope scope) {
        try {
            authorizeCrossTenant(caller, run, scope);
            return true;
        } catch (PipelineNotFoundException notFound) {
            return false;
        }
    }

    private PipelineGrant authorizeCrossTenant(Principal caller, PipelineRun run, PipelineGrant.Scope required) {
        if (grants == null || !features.crossTenant()) {
            throw new PipelineNotFoundException("pipeline run " + run.id() + " not found");
        }
        for (PipelineGrant outbound :
                grants.findByUpstream(run.tenantId(), caller.tenant().value(), run.definitionId())) {
            PipelineGrant inbound =
                    grants.find(caller.tenant().value(), outbound.id()).orElse(null);
            if (!validReadGrant(outbound, inbound, caller.tenant().value(), run, required)) {
                continue;
            }
            if (audit != null) {
                AuditEvent event = AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        GRANT_READ,
                        AuditTargets.PIPELINE_GRANT + outbound.id(),
                        AuditDetails.of(
                                "grantId", outbound.id().toString(),
                                "runId", run.id().toString(),
                                "kind", required.name(),
                                "outcome", "read"),
                        clock.instant());
                unitOfWork.run(() -> audit.append(event));
            }
            return outbound;
        }
        throw new PipelineNotFoundException("pipeline run " + run.id() + " not found");
    }

    private boolean validReadGrant(
            PipelineGrant outbound,
            PipelineGrant inbound,
            UUID recipientTenant,
            PipelineRun run,
            PipelineGrant.Scope required) {
        return outbound != null
                && inbound != null
                && outbound.direction() == PipelineGrant.Direction.OUTBOUND
                && inbound.direction() == PipelineGrant.Direction.INBOUND
                && outbound.tenantId().equals(run.tenantId())
                && outbound.counterpartyTenantId().equals(recipientTenant)
                && inbound.tenantId().equals(recipientTenant)
                && inbound.counterpartyTenantId().equals(run.tenantId())
                && outbound.upstreamDefinitionId().equals(run.definitionId())
                && inbound.upstreamDefinitionId().equals(run.definitionId())
                && outbound.downstreamDefinitionId().equals(inbound.downstreamDefinitionId())
                && outbound.approvedBy() != null
                && inbound.approvedBy() != null
                && outbound.enabled()
                && inbound.enabled()
                && !outbound.expiredAt(clock.instant())
                && !inbound.expiredAt(clock.instant())
                && outbound.scopes().contains(required)
                && inbound.scopes().contains(required);
    }

    public List<ChildLinkAccess> crossTenantChildren(Principal caller, TenantId tenant, UUID parentRunId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireLocalRun(tenant, parentRunId);
        if (crossTenantRuns == null) {
            return List.of();
        }
        List<PipelineCrossTenantRunLink> links = crossTenantRuns.linksByParent(tenant.value(), parentRunId);
        if (grants == null || !features.crossTenant()) {
            return links.stream()
                    .map(link -> new ChildLinkAccess(link.parentStageRunId(), null, null, null, false, link.state()))
                    .toList();
        }
        Map<UUID, PipelineGrant> outbound = new HashMap<>();
        Map<UUID, PipelineGrant> inbound = new HashMap<>();
        List<ChildLinkAccess> access = new ArrayList<>(links.size());
        for (PipelineCrossTenantRunLink link : links) {
            PipelineGrant upstream = outbound.computeIfAbsent(
                    link.grantId(), id -> grants.find(link.parentTenantId(), id).orElse(null));
            PipelineGrant downstream = inbound.computeIfAbsent(
                    link.grantId(), id -> grants.find(link.childTenantId(), id).orElse(null));
            boolean readable = childReadBlocker(caller, link, upstream, downstream, PipelineGrant.Scope.READ_STATUS)
                    .isEmpty();
            access.add(new ChildLinkAccess(
                    link.parentStageRunId(),
                    readable ? link.childTenantId() : null,
                    readable ? link.childRunId() : null,
                    readable ? link.childDefinitionId() : null,
                    readable,
                    link.state()));
        }
        return List.copyOf(access);
    }

    private PipelineCrossTenantRunLink childLink(Principal caller, PipelineRun run) {
        if (crossTenantRuns == null || grants == null || !features.crossTenant()) {
            return null;
        }
        return crossTenantRuns
                .findByChild(run.tenantId(), run.id())
                .filter(link -> link.parentTenantId().equals(caller.tenant().value()))
                .orElse(null);
    }

    private PipelineGrant authorizeChildGrant(
            Principal caller, PipelineCrossTenantRunLink link, PipelineGrant.Scope required) {
        PipelineGrant outbound =
                grants.find(link.parentTenantId(), link.grantId()).orElse(null);
        PipelineGrant inbound =
                grants.find(link.childTenantId(), link.grantId()).orElse(null);
        if (childReadBlocker(caller, link, outbound, inbound, required).isPresent()) {
            throw new PipelineNotFoundException("pipeline run " + link.childRunId() + " not found");
        }
        auditChildGrantRead(caller, link, required);
        return outbound;
    }

    private boolean childGrantAllows(Principal caller, PipelineCrossTenantRunLink link, PipelineGrant.Scope required) {
        PipelineGrant outbound =
                grants.find(link.parentTenantId(), link.grantId()).orElse(null);
        PipelineGrant inbound =
                grants.find(link.childTenantId(), link.grantId()).orElse(null);
        boolean allowed =
                childReadBlocker(caller, link, outbound, inbound, required).isEmpty();
        if (allowed) {
            auditChildGrantRead(caller, link, required);
        }
        return allowed;
    }

    private void auditChildGrantRead(Principal caller, PipelineCrossTenantRunLink link, PipelineGrant.Scope required) {
        if (audit == null) {
            return;
        }
        AuditEvent event = AuditEvent.of(
                caller.tenant(),
                caller.id(),
                GRANT_READ,
                AuditTargets.PIPELINE_GRANT + link.grantId(),
                AuditDetails.of(
                        "grantId", link.grantId().toString(),
                        "runId", link.childRunId().toString(),
                        "kind", required.name(),
                        "outcome", "read"),
                clock.instant());
        unitOfWork.run(() -> audit.append(event));
    }

    private Optional<String> childReadBlocker(
            Principal caller,
            PipelineCrossTenantRunLink link,
            PipelineGrant outbound,
            PipelineGrant inbound,
            PipelineGrant.Scope required) {
        return PipelineGrantValidator.childReadBlocker(
                outbound,
                inbound,
                caller.tenant().value(),
                link.parentDefinitionId(),
                link.childDefinitionId(),
                required,
                clock.instant());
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
