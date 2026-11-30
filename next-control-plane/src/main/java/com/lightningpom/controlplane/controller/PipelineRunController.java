package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.pipeline.PipelineArtifactService;
import com.lightningpom.controlplane.pipeline.PipelineFiles;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineApproval;
import com.lightningpom.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineArtifactStatus;
import com.lightningpom.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.core.pipeline.PipelineCancelResult;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineExecutionMode;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.core.pipeline.PipelineQueueState;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageRetryAccepted;
import com.lightningpom.core.pipeline.PipelineStageRowRole;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTargetKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.DecidePipelineApprovalUseCase;
import com.lightningpom.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.core.usecase.RetryPipelineStageUseCase;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import com.lightningpom.core.usecase.ViewPipelineUseCase;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.ObjectMapper;

/** Run timeline, cursor logs, artifact manifests/downloads, cancellation and rerun. */
@RestController
@RequestMapping("/api/v1/pipeline-runs")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineRunController {

    private final ViewPipelineUseCase view;
    private final ManagePipelinesUseCase definitions;
    private final RunPipelineUseCase runs;
    private final DecidePipelineApprovalUseCase approvalDecisions;
    private final RetryPipelineStageUseCase stageRetries;
    private final PipelineStore store;
    private final PipelineApprovalStore approvals;
    private final PipelineArtifactService artifacts;
    private final PipelineFiles files;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    public PipelineRunController(
            ViewPipelineUseCase view,
            ManagePipelinesUseCase definitions,
            RunPipelineUseCase runs,
            DecidePipelineApprovalUseCase approvalDecisions,
            RetryPipelineStageUseCase stageRetries,
            PipelineStore store,
            PipelineApprovalStore approvals,
            PipelineArtifactService artifacts,
            PipelineFiles files,
            Clock clock) {
        this.view = view;
        this.definitions = definitions;
        this.runs = runs;
        this.approvalDecisions = approvalDecisions;
        this.stageRetries = stageRetries;
        this.store = store;
        this.approvals = approvals;
        this.artifacts = artifacts;
        this.files = files;
        this.clock = clock;
    }

    @GetMapping
    public PageResult<PipelineRunListItemView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "definitionId", required = false) String definitionId,
            @RequestParam(name = "status", required = false) PipelineRunStatus status,
            @RequestParam(name = "from", required = false) Long from,
            @RequestParam(name = "to", required = false) Long to,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        boolean details = PermissionContext.current() != null
                && PermissionContext.current().allows(Action.READ_PIPELINE_DETAILS);
        PageResult<PipelineRun> page = definitions.runs(
                caller,
                caller.tenant(),
                definitionId == null ? null : Uuids.repository(definitionId),
                status,
                from == null ? null : Instant.ofEpochMilli(from),
                to == null ? null : Instant.ofEpochMilli(to),
                PageRequest.of(current, size));
        return page.map(run -> new PipelineRunListItemView(
                details ? run.id() : null,
                run.definitionId(),
                run.runNo(),
                run.status(),
                run.triggerSource(),
                run.execution().executionMode(),
                millis(run.startedAt()),
                millis(run.endedAt())));
    }

    @GetMapping("/{runId}")
    public Object run(@AuthenticationPrincipal Principal caller, @PathVariable String runId) {
        ViewPipelineUseCase.RunAccess access = view.runAccess(caller, caller.tenant(), Uuids.repository(runId));
        if (!access.crossTenant()) {
            return runView(access.run());
        }
        PipelineRun run = access.run();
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

    private PipelineRunView runView(PipelineRun run) {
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
                snapshot(run),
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

    @GetMapping("/{runId}/stages")
    public List<PipelineStageView> stages(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestParam(name = "stageKey", required = false) String stageKey,
            @RequestParam(name = "includeAttempts", defaultValue = "true") boolean includeAttempts) {
        List<PipelineStageRun> rows = view.stages(caller, caller.tenant(), Uuids.repository(runId));
        boolean graph = rows.stream().anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE);
        return rows.stream()
                .filter(stage -> stageKey == null || stage.stageKey().equals(stageKey))
                .filter(stage -> !graph || includeAttempts || stage.rowRole() == PipelineStageRowRole.AGGREGATE)
                .map(stage -> stageView(stage, rows))
                .toList();
    }

    @GetMapping("/{runId}/graph")
    public PipelineGraphView graph(@AuthenticationPrincipal Principal caller, @PathVariable String runId) {
        PipelineRun run = view.run(caller, caller.tenant(), Uuids.repository(runId));
        List<PipelineStageRun> rows = view.stages(caller, caller.tenant(), run.id());
        Map<UUID, ViewPipelineUseCase.ChildLinkAccess> crossTenantChildren = new LinkedHashMap<>();
        for (ViewPipelineUseCase.ChildLinkAccess child : view.crossTenantChildren(caller, caller.tenant(), run.id())) {
            crossTenantChildren.put(child.parentStageRunId(), child);
        }
        PipelineDefinitionSnapshot snapshot = snapshot(run);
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
        Instant now = clock.instant();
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

    @GetMapping("/{runId}/stages/{stageRunId}/logs")
    public PipelineLogView logs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String stageRunId,
            @RequestParam(name = "attempt", required = false) Integer attempt,
            @RequestParam(name = "afterSeq", defaultValue = "1") long afterSeq,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        ViewPipelineUseCase.LogRead read = view.logs(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(stageRunId),
                attempt,
                afterSeq,
                limit);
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

    @GetMapping("/{runId}/artifacts")
    public List<PipelineArtifactView> artifacts(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestParam(name = "stageRunId", required = false) UUID stageRunId,
            @RequestParam(name = "attempt", required = false) Integer attempt) {
        return view
                .artifacts(caller, caller.tenant(), Uuids.repository(runId), stageRunId, attempt, clock.instant())
                .stream()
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
                        index.statusAt(clock.instant())))
                .toList();
    }

    @GetMapping("/{runId}/artifacts/{artifactId}/manifest")
    public PipelineManifestView manifest(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String artifactId,
            @RequestParam(name = "afterPath", required = false) String afterPath,
            @RequestParam(name = "limit", defaultValue = "100") int limit)
            throws IOException {
        PipelineArtifactIndex index = view.artifact(
                caller, caller.tenant(), Uuids.repository(runId), Uuids.repository(artifactId), clock.instant());
        PipelineArtifactService.ManifestPage page = artifacts.manifest(index, afterPath, limit);
        return new PipelineManifestView(page.entries(), page.nextAfterPath(), page.hasMore());
    }

    @GetMapping("/{runId}/artifacts/{artifactId}/download")
    public ResponseEntity<StreamingResponseBody> download(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String artifactId,
            @RequestParam(name = "path") String path)
            throws IOException {
        PipelineArtifactIndex index = view.artifact(
                caller, caller.tenant(), Uuids.repository(runId), Uuids.repository(artifactId), clock.instant());
        PipelineArtifactService.Download download = artifacts.download(index, path);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.setContentLength(download.sizeBytes());
        headers.setContentDisposition(
                ContentDisposition.attachment().filename(download.name()).build());
        StreamingResponseBody body = output -> {
            try (InputStream input = Files.newInputStream(download.file())) {
                input.transferTo(output);
            } finally {
                files.cleanup(download.file());
            }
        };
        return ResponseEntity.ok().headers(headers).body(body);
    }

    @PostMapping("/{runId}/stages/{stageRunId}/approve")
    public PipelineApprovalView approve(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String stageRunId,
            @RequestBody(required = false) DecideApproval body) {
        return view(approvalDecisions.decide(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(stageRunId),
                true,
                body == null ? null : body.comment(),
                clock.instant()));
    }

    @PostMapping("/{runId}/stages/{stageRunId}/reject")
    public PipelineApprovalView reject(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String stageRunId,
            @RequestBody(required = false) DecideApproval body) {
        return view(approvalDecisions.decide(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(stageRunId),
                false,
                body == null ? null : body.comment(),
                clock.instant()));
    }

    private PipelineApprovalView view(PipelineApproval approval) {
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

    @PostMapping("/{runId}/approvals/{approvalId}/approve")
    public PipelineApprovalView approveById(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String approvalId,
            @RequestBody(required = false) DecideApproval body) {
        return view(approvalDecisions.decideByApprovalId(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(approvalId),
                true,
                body == null ? null : body.comment(),
                clock.instant()));
    }

    @PostMapping("/{runId}/approvals/{approvalId}/reject")
    public PipelineApprovalView rejectById(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String approvalId,
            @RequestBody(required = false) DecideApproval body) {
        return view(approvalDecisions.decideByApprovalId(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(approvalId),
                false,
                body == null ? null : body.comment(),
                clock.instant()));
    }

    @PostMapping("/{runId}/pause")
    public PipelineRunView pause(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestBody(required = false) PausePipeline body) {
        return runView(runs.pause(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                body == null ? null : body.reason(),
                clock.instant()));
    }

    @PostMapping("/{runId}/resume")
    public PipelineRunView resume(@AuthenticationPrincipal Principal caller, @PathVariable String runId) {
        return runView(runs.resume(caller, caller.tenant(), Uuids.repository(runId), clock.instant()));
    }

    @PostMapping("/{runId}/retry")
    public ResponseEntity<PipelineRerunAccepted> retry(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestBody(required = false) RerunPipeline body) {
        PipelineRun original = store.findRun(caller.tenant().value(), Uuids.repository(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run not found"));
        if (original.execution().definitionFormatVersion() != 2) {
            throw new PipelineConflictException("v1 runs use the rerun operation", null);
        }
        boolean current = body != null && Boolean.TRUE.equals(body.useCurrentDefinition());
        PipelineDefinitionSnapshot selected = current ? null : snapshot(original);
        var result = runs.rerun(
                caller,
                caller.tenant(),
                original.id(),
                current,
                selected,
                current ? null : original.definitionSnapshotJson(),
                body == null ? null : body.idempotencyKey(),
                clock.instant());
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/pipeline-runs/" + result.run().id()))
                .body(new PipelineRerunAccepted(result.run().id()));
    }

    @PostMapping("/{runId}/stages/{stageRunId}/retry")
    public ResponseEntity<PipelineStageRetryAccepted> retryStage(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String stageRunId,
            @RequestBody RetryStage body) {
        PipelineStageRetryAccepted accepted = stageRetries.retry(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(stageRunId),
                body == null ? null : body.instanceKey(),
                body == null ? null : body.targetKey(),
                body == null ? null : body.idempotencyKey(),
                clock.instant());
        return ResponseEntity.accepted().body(accepted);
    }

    @PostMapping("/{runId}/cancel")
    public ResponseEntity<PipelineCancelView> cancel(
            @AuthenticationPrincipal Principal caller, @PathVariable String runId) {
        var result = runs.cancel(caller, caller.tenant(), Uuids.repository(runId), clock.instant());
        return ResponseEntity.status(
                        result.outcome() == PipelineCancelOutcome.ACCEPTED ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(new PipelineCancelView(
                        result.outcome(), result.runId(), result.status(), millis(result.cancelRequestedAt())));
    }

    @PostMapping("/{runId}/rerun")
    public ResponseEntity<PipelineRerunAccepted> rerun(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestBody(required = false) RerunPipeline body) {
        PipelineRun original = store.findRun(caller.tenant().value(), Uuids.repository(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run not found"));
        boolean current = body != null && Boolean.TRUE.equals(body.useCurrentDefinition());
        PipelineDefinitionSnapshot snapshot = current ? null : snapshot(original);
        var result = runs.rerun(
                caller,
                caller.tenant(),
                original.id(),
                current,
                snapshot,
                current ? null : original.definitionSnapshotJson(),
                body == null ? null : body.idempotencyKey(),
                clock.instant());
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/pipeline-runs/" + result.run().id()))
                .body(new PipelineRerunAccepted(result.run().id()));
    }

    private static Long millis(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }

    private PipelineDefinitionSnapshot snapshot(PipelineRun run) {
        try {
            return mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("stored definition snapshot is invalid", e);
        }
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
                : store.notification(executionStage.tenantId(), executionStage.notificationDeliveryId())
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
                store.releaseBatchIds(executionStage.tenantId(), executionStage.id()),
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
                approval == null ? null : view(approval),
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

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String json) {
        try {
            return mapper.readValue(json, Map.class);
        } catch (RuntimeException _) {
            return Map.of();
        }
    }

    public record PipelineGraphView(List<PipelineGraphNodeView> nodes, List<PipelineGraphEdgeView> edges) {}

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

    public record PipelineGraphNodeView(
            String id,
            String parentId,
            String stageKey,
            com.lightningpom.core.pipeline.PipelineStageKind kind,
            int positionIndex,
            PipelineStageStatus status,
            String reason,
            String errorCode,
            int currentAttempt,
            int maxAttempts,
            String instanceKey,
            int instanceIndex,
            String targetKey,
            String matrixValuesJson,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            Long durationMillis,
            String conditionResult,
            String joinResult,
            PipelineQueueState queueState,
            String concurrencyKey,
            UUID subRunId,
            UUID subRunTenantId,
            UUID subRunDefinitionId,
            String blockingReason,
            Map<String, Object> outputs) {}

    public record PipelineGraphEdgeView(
            String id, String from, String to, String fromStageKey, String toStageKey, String when, String state) {}

    public record PipelineRunView(
            UUID id,
            UUID definitionId,
            int definitionVersion,
            long runNo,
            PipelineRunStatus status,
            PipelineTriggerSource triggerSource,
            String triggeredBy,
            UUID rerunOf,
            Long cancelRequestedAtEpochMillis,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            String errorCode,
            String errorMessage,
            PipelineDefinitionSnapshot definitionSnapshot,
            int formatVersion,
            Integer definitionRevision,
            PipelineExecutionMode executionMode,
            Integer activeSlot,
            String concurrencyKey,
            PipelineQueueState queueState,
            Long queuedAtEpochMillis,
            Long queueExpiresAtEpochMillis,
            UUID parentRunId,
            UUID rootRunId,
            UUID parentStageRunId,
            int callDepth,
            int chainDepth,
            Map<String, Object> parameters,
            Map<String, Object> outputs) {}

    public record PipelineStageView(
            UUID stageRunId,
            String stageKey,
            int attempt,
            String targetKey,
            PipelineStageStatus status,
            int configVersion,
            String configJson,
            String resolvedConfigJson,
            PipelineTargetKind targetKind,
            UUID targetId,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID releaseBatchId,
            List<UUID> releaseBatchIds,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            String reason,
            String errorCode,
            String errorMessage,
            Long cancelRequestedAtEpochMillis,
            PipelineCancelResult cancelAckResult,
            Long cancelAckAtEpochMillis,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            PipelineNotificationStatus notificationStatus,
            Integer notificationAttempts,
            String notificationLastError,
            PipelineApprovalView approval,
            UUID attemptStageRunId,
            PipelineStageRowRole rowRole,
            String instanceKey,
            int instanceIndex,
            String matrixValuesJson,
            UUID aggregateStageRunId,
            UUID parentStageRunId,
            int maxAttempts,
            int currentAttempt,
            Long nextRetryAtEpochMillis,
            String lastFailureCode,
            String conditionResult,
            String joinResult,
            Map<String, Object> outputs,
            String concurrencyKey,
            PipelineQueueState queueState,
            int priority,
            Long queuedAtEpochMillis,
            Long queueExpiresAtEpochMillis,
            String claimToken,
            Long claimExpiresAtEpochMillis) {}

    private static String redactLogText(String text) {
        if (text == null) {
            return null;
        }
        return text.replaceAll("(?i)(authorization|token|secret|password|api[_-]?key)=([^\\s,;]+)", "$1=[REDACTED]")
                .replaceAll("(?i)(https?://)[^/@\\s:]+:[^/@\\s]+@", "$1[REDACTED]@")
                .replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "[id]");
    }

    public record CrossTenantRunView(
            UUID id,
            UUID definitionId,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            boolean outputsAllowed,
            Map<String, Object> outputs) {}

    public record PipelineLogEntryView(long seq, String stream, String text) {}

    public record PipelineLogView(List<PipelineLogEntryView> entries, long nextSeq, boolean done, boolean truncated) {
        public PipelineLogView {
            entries = List.copyOf(entries);
        }
    }

    public record PipelineArtifactView(
            UUID id,
            UUID stageRunId,
            int attempt,
            UUID buildRunId,
            UUID configId,
            long buildNo,
            UUID runnerId,
            String artifactRoot,
            String manifestPath,
            String manifestSha256,
            int fileCount,
            long totalBytes,
            Long expiresAtEpochMillis,
            PipelineArtifactStatus status) {}

    public record PipelineManifestView(
            List<PipelineArtifactService.Entry> entries, String nextAfterPath, boolean hasMore) {}

    public record PipelineCancelView(
            PipelineCancelOutcome outcome, UUID runId, PipelineRunStatus status, Long cancelRequestedAtEpochMillis) {}

    public record DecideApproval(String comment) {}

    public record RetryStage(String instanceKey, String targetKey, String idempotencyKey) {}

    public record PipelineApprovalView(
            UUID id,
            UUID stageRunId,
            PipelineApprovalStatus status,
            Long requestedAtEpochMillis,
            Long deadlineAtEpochMillis,
            List<UUID> approverIds,
            Long decidedAtEpochMillis,
            String decidedBy,
            String comment,
            List<PipelineApprovalVoteView> votes) {}

    public record PipelineApprovalVoteView(
            UUID approverId, String decision, String comment, Long decidedAtEpochMillis) {}

    public record RerunPipeline(Boolean useCurrentDefinition, String idempotencyKey) {}

    public record PausePipeline(String reason) {}

    public record PipelineRerunAccepted(UUID id) {}

    public record PipelineRunListItemView(
            UUID id,
            UUID definitionId,
            long runNo,
            PipelineRunStatus status,
            PipelineTriggerSource triggerSource,
            PipelineExecutionMode executionMode,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis) {}
}
