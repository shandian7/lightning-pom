package com.lightningpom.controlplane.pipeline.view;

import static com.lightningpom.controlplane.pipeline.view.PipelineRunViews.*;

import com.lightningpom.controlplane.pipeline.PipelineArtifactService;
import com.lightningpom.core.pipeline.PipelineApproval;
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineArtifactStore;
import com.lightningpom.core.pipeline.PipelineCancelResultView;
import com.lightningpom.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineNotificationStore;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineStageRowRole;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.usecase.ViewPipelineUseCase;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns pipeline run rows and use-case answers into the controller's serialized views.
 *
 * <p>Mapping used to live inside {@code PipelineRunController}; moving it beside the view records keeps the
 * controller to routing/authorization and lets the field assembly (including the wide stage view) be tested
 * without Spring MVC. JSON field names and order are unchanged: the records are the same declarations,
 * only relocated.
 */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineRunViewAssembler {

    private final PipelineNotificationStore notifications;
    private final PipelineArtifactStore artifacts;
    private final PipelineApprovalStore approvals;
    private final ObjectMapper mapper = new ObjectMapper();

    public PipelineRunViewAssembler(
            PipelineNotificationStore notifications, PipelineArtifactStore artifacts, PipelineApprovalStore approvals) {
        this.notifications = notifications;
        this.artifacts = artifacts;
        this.approvals = approvals;
    }

    public PipelineRunListItemView listItem(PipelineRun run, boolean details) {
        return new PipelineRunListItemView(
                details ? run.id() : null,
                run.definitionId(),
                run.runNo(),
                run.status(),
                run.triggerSource(),
                run.execution().executionMode(),
                millis(run.startedAt()),
                millis(run.endedAt()));
    }

    public PipelineRunView runView(PipelineRun run) {
        return new PipelineRunView(
                run.id(),
                run.definitionId(),
                run.definitionVersion(),
                run.runNo(),
                run.status(),
                run.triggerSource(),
                run.triggeredBy(),
                run.rerunOf(),
                millis(run.cancelRequestedAt()),
                millis(run.startedAt()),
                millis(run.endedAt()),
                run.errorCode(),
                run.errorMessage(),
                snapshotOf(run),
                run.execution().definitionFormatVersion(),
                run.execution().definitionRevision(),
                run.execution().executionMode(),
                run.activeSlot(),
                run.execution().concurrencyKey(),
                run.execution().queueState(),
                millis(run.execution().queuedAt()),
                millis(run.execution().queueExpiresAt()),
                run.execution().parentRunId(),
                run.execution().rootRunId(),
                run.execution().parentStageRunId(),
                run.execution().callDepth(),
                run.execution().chainDepth(),
                readMap(run.execution().parametersJson()),
                readMap(run.execution().outputsJson()));
    }

    public CrossTenantRunView crossTenantRunView(PipelineRun run, ViewPipelineUseCase.RunAccess access) {
        return new CrossTenantRunView(
                run.id(),
                run.definitionId(),
                run.status(),
                run.errorCode(),
                run.errorMessage(),
                millis(run.startedAt()),
                millis(run.endedAt()),
                access.outputsAllowed(),
                access.outputsAllowed() ? readMap(run.execution().outputsJson()) : Map.of());
    }

    public List<PipelineStageView> stages(List<PipelineStageRun> rows, String stageKey, boolean includeAttempts) {
        boolean graph = rows.stream().anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE);
        return rows.stream()
                .filter(stage -> stageKey == null || stage.stageKey().equals(stageKey))
                .filter(stage -> !graph || includeAttempts || stage.rowRole() == PipelineStageRowRole.AGGREGATE)
                .map(stage -> stageView(stage, rows))
                .toList();
    }

    public PipelineGraphView graph(
            PipelineDefinitionSnapshot snapshot,
            List<PipelineStageRun> rows,
            List<ViewPipelineUseCase.ChildLinkAccess> children,
            Instant now) {
        Map<UUID, ViewPipelineUseCase.ChildLinkAccess> crossTenantChildren = new LinkedHashMap<>();
        for (ViewPipelineUseCase.ChildLinkAccess child : children) {
            crossTenantChildren.put(child.parentStageRunId(), child);
        }
        Map<String, PipelineStageSnapshot> definitions = new LinkedHashMap<>();
        for (var definition : snapshot.stages()) {
            definitions.put(definition.stageKey(), definition);
        }
        boolean instanceGraph = rows.stream().anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE);
        Map<String, PipelineStageRun> topLevel = new LinkedHashMap<>();
        Map<UUID, PipelineStageRun> instances = new LinkedHashMap<>();
        for (PipelineStageRun row : rows) {
            if (row.execution().parentStageRunId() == null) {
                if (!instanceGraph || row.rowRole() == PipelineStageRowRole.AGGREGATE) {
                    topLevel.putIfAbsent(row.stageKey(), row);
                }
            } else if (row.rowRole() == PipelineStageRowRole.AGGREGATE) {
                instances.put(row.id(), row);
            }
        }
        Map<String, String> nodeIds = new LinkedHashMap<>();
        List<PipelineGraphNodeView> nodes = new ArrayList<>();
        for (var definition : snapshot.stages()) {
            PipelineStageRun stage = topLevel.get(definition.stageKey());
            String nodeId = stage == null
                    ? "stage:" + definition.stageKey()
                    : stage.id().toString();
            nodeIds.put(definition.stageKey(), nodeId);
            nodes.add(graphNode(
                    nodeId, null, definition, stage, now, stage == null ? null : crossTenantChildren.get(stage.id())));
        }
        for (PipelineStageRun instance : instances.values()) {
            PipelineStageSnapshot definition = definitions.get(instance.stageKey());
            if (definition != null) {
                nodes.add(graphNode(
                        instance.id().toString(),
                        instance.execution().parentStageRunId().toString(),
                        definition,
                        instance,
                        now,
                        crossTenantChildren.get(instance.id())));
            }
        }
        List<PipelineGraphEdgeView> edges = new ArrayList<>();
        for (var definition : snapshot.stages()) {
            String toId = nodeIds.get(definition.stageKey());
            for (var dependency : definition.dependsOn()) {
                String fromId = nodeIds.get(dependency.stageKey());
                PipelineStageRun upstream = topLevel.get(dependency.stageKey());
                edges.add(new PipelineGraphEdgeView(
                        fromId + "->" + toId,
                        fromId,
                        toId,
                        dependency.stageKey(),
                        definition.stageKey(),
                        dependency.when(),
                        upstream == null || !upstream.isTerminal() ? "WAITING" : "TERMINAL"));
            }
        }
        return new PipelineGraphView(nodes, edges);
    }

    public PipelineLogView logs(ViewPipelineUseCase.LogRead read, long afterSeq, int limit) {
        List<PipelineLogEntryView> entries = new ArrayList<>();
        boolean hasMore = false;
        long next = afterSeq;
        for (var chunk : read.chunks()) {
            for (String line : chunk.content().lines().toList()) {
                PipelineLogEntryView entry = mapper.readValue(line, PipelineLogEntryView.class);
                if (entry.seq() < afterSeq) {
                    continue;
                }
                if (entries.size() < limit) {
                    entries.add(
                            read.crossTenant()
                                    ? new PipelineLogEntryView(entry.seq(), entry.stream(), redactLogText(entry.text()))
                                    : entry);
                    next = entry.seq() + 1;
                } else {
                    hasMore = true;
                }
            }
        }
        return new PipelineLogView(entries, next, read.done() && !hasMore, read.truncated());
    }

    public List<PipelineArtifactView> artifacts(List<PipelineArtifactIndex> indices, Instant now) {
        return indices.stream()
                .map(index -> new PipelineArtifactView(
                        index.id(),
                        index.stageRunId(),
                        index.attempt(),
                        index.buildRunId(),
                        index.configId(),
                        index.buildNo(),
                        index.runnerId(),
                        index.artifactRoot(),
                        index.manifestPath(),
                        index.manifestSha256(),
                        index.fileCount(),
                        index.totalBytes(),
                        millis(index.expiresAt()),
                        index.statusAt(now)))
                .toList();
    }

    public PipelineApprovalView approval(PipelineApproval approval) {
        List<PipelineApprovalVoteView> votes = approvals.votes(approval.tenantId(), approval.id()).stream()
                .map(vote -> new PipelineApprovalVoteView(
                        vote.approverId(), vote.decision().name(), vote.comment(), millis(vote.decidedAt())))
                .toList();
        return new PipelineApprovalView(
                approval.id(),
                approval.stageRunId(),
                approval.status(),
                millis(approval.requestedAt()),
                millis(approval.deadlineAt()),
                approval.approverIds(),
                millis(approval.decidedAt()),
                approval.decidedBy(),
                approval.comment(),
                votes);
    }

    public PipelineManifestView manifest(PipelineArtifactService.ManifestPage page) {
        return new PipelineManifestView(page.entries(), page.nextAfterPath(), page.hasMore());
    }

    public PipelineRerunAccepted rerunAccepted(UUID id) {
        return new PipelineRerunAccepted(id);
    }

    public PipelineCancelView cancel(PipelineCancelResultView result) {
        return new PipelineCancelView(
                result.outcome(), result.runId(), result.status(), millis(result.cancelRequestedAt()));
    }

    private PipelineStageView stageView(PipelineStageRun stage, List<PipelineStageRun> rows) {
        PipelineStageRun currentAttempt = stage.rowRole() == PipelineStageRowRole.AGGREGATE
                ? rows.stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT
                                && stage.id().equals(row.aggregateStageRunId())
                                && row.currentAttempt() == stage.currentAttempt())
                        .findFirst()
                        .orElse(null)
                : stage;
        PipelineStageRun executionStage = currentAttempt == null ? stage : currentAttempt;
        PipelineNotificationDelivery delivery = executionStage.notificationDeliveryId() == null
                ? null
                : notifications
                        .notification(executionStage.tenantId(), executionStage.notificationDeliveryId())
                        .orElse(null);
        PipelineApproval approval =
                approvals.find(executionStage.tenantId(), executionStage.id()).orElse(null);
        return new PipelineStageView(
                stage.id(),
                stage.stageKey(),
                stage.attempt(),
                stage.targetKey(),
                stage.status(),
                executionStage.configVersion(),
                executionStage.configJson(),
                executionStage.resolvedConfigJson(),
                executionStage.targetKind(),
                executionStage.targetId(),
                executionStage.upstreamStageRunId(),
                executionStage.buildRunId(),
                executionStage.releaseBatchId(),
                artifacts.releaseBatchIds(executionStage.tenantId(), executionStage.id()),
                executionStage.scriptRunId(),
                executionStage.commandRunId(),
                executionStage.notificationDeliveryId(),
                executionStage.runnerId(),
                stage.reason(),
                stage.errorCode(),
                stage.errorMessage(),
                millis(executionStage.cancelRequestedAt()),
                executionStage.cancelAckResult(),
                millis(executionStage.cancelAckAt()),
                millis(stage.startedAt()),
                millis(stage.endedAt()),
                delivery == null ? null : delivery.status(),
                delivery == null ? null : delivery.attempts(),
                delivery == null ? null : delivery.lastError(),
                approval == null ? null : approval(approval),
                currentAttempt == null ? null : currentAttempt.id(),
                stage.rowRole(),
                stage.execution().instanceKey(),
                stage.execution().instanceIndex(),
                stage.execution().matrixValuesJson(),
                stage.execution().aggregateStageRunId(),
                stage.execution().parentStageRunId(),
                stage.execution().maxAttempts(),
                stage.currentAttempt(),
                millis(stage.nextRetryAt()),
                stage.execution().lastFailureCode(),
                stage.execution().conditionResult(),
                stage.execution().joinResult(),
                readMap(stage.execution().outputsJson()),
                stage.execution().concurrencyKey(),
                stage.execution().queueState(),
                stage.execution().priority(),
                millis(stage.execution().queuedAt()),
                millis(stage.execution().queueExpiresAt()),
                stage.execution().claimToken(),
                millis(stage.execution().claimExpiresAt()));
    }

    private PipelineGraphNodeView graphNode(
            String id,
            String parentId,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            Instant now,
            ViewPipelineUseCase.ChildLinkAccess crossTenant) {
        PipelineStageStatus status = stage == null ? PipelineStageStatus.PENDING : stage.status();
        Long startedAt = millis(stage == null ? null : stage.startedAt());
        Long endedAt = millis(stage == null ? null : stage.endedAt());
        Long durationMillis = startedAt == null ? null : (endedAt == null ? now.toEpochMilli() : endedAt) - startedAt;
        String conditionResult = stage == null ? null : stage.execution().conditionResult();
        String joinResult = stage == null ? null : stage.execution().joinResult();
        String blockingReason = stage == null
                ? "WAITING_DEPENDENCIES"
                : stage.reason() != null
                        ? stage.reason()
                        : stage.errorCode() != null
                                ? stage.errorCode()
                                : "FALSE".equals(conditionResult)
                                        ? "CONDITION_FALSE"
                                        : joinResult != null
                                                ? joinResult
                                                : stage.execution().queueState() != null
                                                        ? stage.execution()
                                                                .queueState()
                                                                .name()
                                                        : null;
        UUID subRunId = stage == null ? null : stage.execution().subRunId();
        UUID subRunTenantId = null;
        UUID subRunDefinitionId = localSubRunDefinition(definition);
        if (crossTenant != null) {
            if (crossTenant.linkState() == PipelineCrossTenantRunLink.State.FAILED) {
                blockingReason = "SUBPIPELINE_CALLBACK_FAILED";
            }
            if (crossTenant.readable()) {
                subRunId = crossTenant.childRunId();
                subRunTenantId = crossTenant.childTenantId();
                subRunDefinitionId = crossTenant.childDefinitionId();
            } else {
                subRunId = null;
                subRunDefinitionId = null;
            }
        }
        return new PipelineGraphNodeView(
                id,
                parentId,
                definition.stageKey(),
                definition.kind(),
                definition.positionIndex(),
                status,
                stage == null ? null : stage.reason(),
                stage == null ? null : stage.errorCode(),
                stage == null ? 0 : stage.currentAttempt(),
                stage == null ? 1 : stage.execution().maxAttempts(),
                stage == null ? "" : stage.execution().instanceKey(),
                stage == null ? 0 : stage.execution().instanceIndex(),
                stage == null ? "" : stage.targetKey(),
                stage == null ? "{}" : stage.execution().matrixValuesJson(),
                startedAt,
                endedAt,
                durationMillis,
                conditionResult,
                joinResult,
                stage == null ? null : stage.execution().queueState(),
                stage == null ? null : stage.execution().concurrencyKey(),
                subRunId,
                subRunTenantId,
                subRunDefinitionId,
                blockingReason,
                stage == null ? Map.of() : readMap(stage.execution().outputsJson()));
    }

    private static UUID localSubRunDefinition(PipelineStageSnapshot definition) {
        if (definition.orchestration().pipeline() == null) {
            return null;
        }
        try {
            return UUID.fromString(definition.orchestration().pipeline().definitionId());
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    public PipelineDefinitionSnapshot snapshotOf(PipelineRun run) {
        try {
            return mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("stored definition snapshot is invalid", e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String json) {
        try {
            return mapper.readValue(json, Map.class);
        } catch (RuntimeException _) {
            return Map.of();
        }
    }

    private static String redactLogText(String text) {
        if (text == null) {
            return null;
        }
        return text.replaceAll("(?i)(authorization|token|secret|password|api[_-]?key)=([^\\s,;]+)", "$1=[REDACTED]")
                .replaceAll("(?i)(https?://)[^/@\\s:]+:[^/@\\s]+@", "$1[REDACTED]@")
                .replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "[id]");
    }

    public static Long millis(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }
}
