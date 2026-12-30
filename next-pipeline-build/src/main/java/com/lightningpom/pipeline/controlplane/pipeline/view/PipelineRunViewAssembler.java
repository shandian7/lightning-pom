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
package com.lightningpom.pipeline.controlplane.pipeline.view;

import static com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.*;

import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewDefinition;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewLifecycle;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewLineage;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewPayloads;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewQueue;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineArtifactService;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResultView;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.usecase.ViewPipelineUseCase;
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

    private final PipelineApprovalStore approvals;
    private final ObjectMapper mapper = new ObjectMapper();
    private final PipelineStageViews stageViews;

    public PipelineRunViewAssembler(
            PipelineNotificationStore notifications, PipelineArtifactStore artifacts, PipelineApprovalStore approvals) {
        this.approvals = approvals;
        this.stageViews = new PipelineStageViews(notifications, artifacts, approvals, mapper);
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
                new RunViewIdentity(run.id(), run.definitionId(), run.definitionVersion(), run.runNo(), run.status()),
                new RunViewLifecycle(
                        run.triggerSource(),
                        run.triggeredBy(),
                        run.rerunOf(),
                        millis(run.cancelRequestedAt()),
                        millis(run.startedAt()),
                        millis(run.endedAt()),
                        run.errorCode(),
                        run.errorMessage()),
                new RunViewDefinition(
                        snapshotOf(run),
                        run.execution().definitionFormatVersion(),
                        run.execution().definitionRevision(),
                        run.execution().executionMode(),
                        run.activeSlot()),
                new RunViewQueue(
                        run.execution().concurrencyKey(),
                        run.execution().queueState(),
                        millis(run.execution().queuedAt()),
                        millis(run.execution().queueExpiresAt())),
                new RunViewLineage(
                        run.execution().parentRunId(),
                        run.execution().rootRunId(),
                        run.execution().parentStageRunId(),
                        run.execution().callDepth(),
                        run.execution().chainDepth()),
                new RunViewPayloads(
                        stageViews.readMap(run.execution().parametersJson()),
                        stageViews.readMap(run.execution().outputsJson())));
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
                access.outputsAllowed() ? stageViews.readMap(run.execution().outputsJson()) : Map.of());
    }

    public List<PipelineStageView> stages(List<PipelineStageRun> rows, String stageKey, boolean includeAttempts) {
        boolean graph = rows.stream().anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE);
        return rows.stream()
                .filter(stage -> stageKey == null || stage.stageKey().equals(stageKey))
                .filter(stage -> !graph || includeAttempts || stage.rowRole() == PipelineStageRowRole.AGGREGATE)
                .map(stage -> stageViews.stageView(stage, rows))
                .toList();
    }

    public PipelineGraphView graph(
            PipelineDefinitionSnapshot snapshot,
            List<PipelineStageRun> rows,
            List<ViewPipelineUseCase.ChildLinkAccess> children,
            Instant now) {
        Map<UUID, ViewPipelineUseCase.ChildLinkAccess> crossTenantChildren = indexChildren(children);
        Map<String, PipelineStageSnapshot> definitions = indexDefinitions(snapshot);
        boolean instanceGraph = rows.stream().anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE);
        Map<String, PipelineStageRun> topLevel = new LinkedHashMap<>();
        Map<UUID, PipelineStageRun> instances = new LinkedHashMap<>();
        collectRows(rows, instanceGraph, topLevel, instances);
        Map<String, String> nodeIds = new LinkedHashMap<>();
        List<PipelineGraphNodeView> nodes = new ArrayList<>();
        addStageNodes(snapshot, topLevel, crossTenantChildren, now, nodeIds, nodes);
        addInstanceNodes(instances, definitions, crossTenantChildren, now, nodes);
        return new PipelineGraphView(nodes, buildEdges(snapshot, nodeIds, topLevel));
    }

    private static Map<UUID, ViewPipelineUseCase.ChildLinkAccess> indexChildren(
            List<ViewPipelineUseCase.ChildLinkAccess> children) {
        Map<UUID, ViewPipelineUseCase.ChildLinkAccess> indexed = new LinkedHashMap<>();
        for (ViewPipelineUseCase.ChildLinkAccess child : children) {
            indexed.put(child.parentStageRunId(), child);
        }
        return indexed;
    }

    private static Map<String, PipelineStageSnapshot> indexDefinitions(PipelineDefinitionSnapshot snapshot) {
        Map<String, PipelineStageSnapshot> definitions = new LinkedHashMap<>();
        for (var definition : snapshot.stages()) {
            definitions.put(definition.stageKey(), definition);
        }
        return definitions;
    }

    private static void collectRows(
            List<PipelineStageRun> rows,
            boolean instanceGraph,
            Map<String, PipelineStageRun> topLevel,
            Map<UUID, PipelineStageRun> instances) {
        for (PipelineStageRun row : rows) {
            if (row.execution().parentStageRunId() == null) {
                if (!instanceGraph || row.rowRole() == PipelineStageRowRole.AGGREGATE) {
                    topLevel.putIfAbsent(row.stageKey(), row);
                }
            } else if (row.rowRole() == PipelineStageRowRole.AGGREGATE) {
                instances.put(row.id(), row);
            }
        }
    }

    private void addStageNodes(
            PipelineDefinitionSnapshot snapshot,
            Map<String, PipelineStageRun> topLevel,
            Map<UUID, ViewPipelineUseCase.ChildLinkAccess> crossTenantChildren,
            Instant now,
            Map<String, String> nodeIds,
            List<PipelineGraphNodeView> nodes) {
        for (var definition : snapshot.stages()) {
            PipelineStageRun stage = topLevel.get(definition.stageKey());
            String nodeId = stage == null
                    ? "stage:" + definition.stageKey()
                    : stage.id().toString();
            nodeIds.put(definition.stageKey(), nodeId);
            nodes.add(stageViews.graphNode(
                    nodeId, null, definition, stage, now, stage == null ? null : crossTenantChildren.get(stage.id())));
        }
    }

    private void addInstanceNodes(
            Map<UUID, PipelineStageRun> instances,
            Map<String, PipelineStageSnapshot> definitions,
            Map<UUID, ViewPipelineUseCase.ChildLinkAccess> crossTenantChildren,
            Instant now,
            List<PipelineGraphNodeView> nodes) {
        for (PipelineStageRun instance : instances.values()) {
            PipelineStageSnapshot definition = definitions.get(instance.stageKey());
            if (definition != null) {
                nodes.add(stageViews.graphNode(
                        instance.id().toString(),
                        instance.execution().parentStageRunId().toString(),
                        definition,
                        instance,
                        now,
                        crossTenantChildren.get(instance.id())));
            }
        }
    }

    private static List<PipelineGraphEdgeView> buildEdges(
            PipelineDefinitionSnapshot snapshot, Map<String, String> nodeIds, Map<String, PipelineStageRun> topLevel) {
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
        return edges;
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
                if (entries.size() >= limit) {
                    hasMore = true;
                    continue;
                }
                entries.add(read.crossTenant() ? redactEntry(entry) : entry);
                next = entry.seq() + 1;
            }
        }
        return new PipelineLogView(entries, next, read.done() && !hasMore, read.truncated());
    }

    private static PipelineLogEntryView redactEntry(PipelineLogEntryView entry) {
        return new PipelineLogEntryView(entry.seq(), entry.stream(), redactLogText(entry.text()));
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

    public PipelineDefinitionSnapshot snapshotOf(PipelineRun run) {
        try {
            return mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("stored definition snapshot is invalid", e);
        }
    }

    @SuppressWarnings("unchecked")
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
