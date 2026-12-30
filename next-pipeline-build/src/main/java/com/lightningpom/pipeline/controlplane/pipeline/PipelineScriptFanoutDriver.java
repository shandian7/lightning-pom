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

import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Handles v1 script fan-out stages that target multiple agents under a single parent stage row.
 */
final class PipelineScriptFanoutDriver {

    interface Host {
        PipelineStageRun stage(
                PipelineRun run,
                PipelineStageSnapshot definition,
                String resolvedJson,
                PipelineTargetKind targetKind,
                UUID targetId,
                String targetKey);

        void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage);

        void execute(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                Resolved resolved,
                boolean graphMode);

        boolean finishStage(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        String writeJson(Object value);
    }

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final Host host;

    PipelineScriptFanoutDriver(PipelineStore store, UnitOfWork unitOfWork, Clock clock, Host host) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.host = host;
    }

    boolean isScriptFanout(PipelineStageSnapshot definition) {
        return definition.kind() == PipelineStageKind.SCRIPT
                && definition.config().agentId() == null
                && !definition.config().agentIds().isEmpty();
    }

    void drive(PipelineRun run, PipelineStageSnapshot definition) {
        List<PipelineStageRun> current = new ArrayList<>(store.stages(run.tenantId(), run.id()));
        PipelineStageRun parent = findParent(current, definition);
        if (parent == null) {
            createScriptFanout(run, definition);
            return;
        }
        List<PipelineStageRun> children = fanoutChildren(current, definition);
        addMissingChildren(run, definition, children);
        startQueuedChildren(run, definition, children);
        observeRunningChildren(run, definition, children);
        if (children.stream().allMatch(PipelineStageRun::isTerminal)) {
            host.finishStage(run, definition, parent, fanoutStatus(children), fanoutError(children), null, null);
        }
    }

    private static PipelineStageRun findParent(List<PipelineStageRun> current, PipelineStageSnapshot definition) {
        return current.stream()
                .filter(stage -> stage.stageKey().equals(definition.stageKey())
                        && stage.targetKey().isEmpty())
                .findFirst()
                .orElse(null);
    }

    private static List<PipelineStageRun> fanoutChildren(
            List<PipelineStageRun> current, PipelineStageSnapshot definition) {
        return current.stream()
                .filter(stage -> stage.stageKey().equals(definition.stageKey())
                        && !stage.targetKey().isEmpty())
                .toList();
    }

    private void addMissingChildren(
            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> children) {
        for (UUID agentId : definition.config().agentIds()) {
            String targetKey = agentId.toString();
            if (children.stream().anyMatch(child -> child.targetKey().equals(targetKey))) {
                continue;
            }
            PipelineStageSnapshot childDefinition = scriptFanoutDefinition(definition, agentId);
            PipelineStageRun child = host.stage(
                    run,
                    childDefinition,
                    fanoutResolvedJson(childDefinition),
                    PipelineTargetKind.AGENT,
                    agentId,
                    targetKey);
            unitOfWork.run(() -> {
                store.createStage(child, run.fencingToken());
                if (!store.startStage(
                        run.tenantId(),
                        child.id(),
                        run.fencingToken(),
                        clock.instant(),
                        clock.instant().plusSeconds(definition.timeoutSeconds()))) {
                    throw new IllegalStateException("fan-out child could not start under the current lease");
                }
            });
            children.add(child);
        }
    }

    private void startQueuedChildren(
            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> children) {
        for (PipelineStageRun child : children) {
            if (child.status() == PipelineStageStatus.QUEUED) {
                store.startStage(
                        run.tenantId(),
                        child.id(),
                        run.fencingToken(),
                        clock.instant(),
                        clock.instant().plusSeconds(definition.timeoutSeconds()));
            }
        }
    }

    private void observeRunningChildren(
            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> children) {
        for (PipelineStageRun child : children) {
            if (child.status() == PipelineStageStatus.RUNNING) {
                host.observe(run, scriptFanoutDefinition(definition, child.targetId()), child);
            }
        }
    }

    private void createScriptFanout(PipelineRun run, PipelineStageSnapshot definition) {
        PipelineStageRun parent = host.stage(run, definition, fanoutResolvedJson(definition), null, null, "");
        List<PipelineStageRun> children = definition.config().agentIds().stream()
                .map(agentId -> {
                    PipelineStageSnapshot childDefinition = scriptFanoutDefinition(definition, agentId);
                    return host.stage(
                            run,
                            childDefinition,
                            fanoutResolvedJson(childDefinition),
                            PipelineTargetKind.AGENT,
                            agentId,
                            agentId.toString());
                })
                .toList();
        Instant now = clock.instant();
        unitOfWork.run(() -> {
            store.createStage(parent, run.fencingToken());
            store.startStage(
                    run.tenantId(), parent.id(), run.fencingToken(), now, now.plusSeconds(definition.timeoutSeconds()));
            for (PipelineStageRun child : children) {
                store.createStage(child, run.fencingToken());
                store.startStage(
                        run.tenantId(),
                        child.id(),
                        run.fencingToken(),
                        now,
                        now.plusSeconds(definition.timeoutSeconds()));
            }
        });
        for (PipelineStageRun child : children) {
            host.execute(
                    run,
                    scriptFanoutDefinition(definition, child.targetId()),
                    child,
                    new Resolved(
                            child.resolvedConfigJson(),
                            child.targetKind(),
                            child.targetId(),
                            null,
                            null,
                            null,
                            List.of()),
                    false);
        }
    }

    private PipelineStageSnapshot scriptFanoutDefinition(PipelineStageSnapshot definition, UUID agentId) {
        PipelineStageConfig config = PipelineStageConfig.script(
                definition.config().scriptId(),
                agentId,
                definition.config().variables(),
                definition.config().secretRefs(),
                definition.config().environment());
        return new PipelineStageSnapshot(
                definition.stageKey(),
                definition.kind(),
                definition.positionIndex(),
                definition.configVersion(),
                config,
                definition.failurePolicy(),
                definition.runIf(),
                definition.timeoutSeconds(),
                definition.enabled(),
                definition.parallelGroup());
    }

    private String fanoutResolvedJson(PipelineStageSnapshot definition) {
        Map<String, Object> resolved = new LinkedHashMap<>();
        resolved.put("scriptId", definition.config().scriptId().toString());
        resolved.put(
                "agentId",
                definition.config().agentId() == null
                        ? null
                        : definition.config().agentId().toString());
        resolved.put(
                "agentIds",
                definition.config().agentIds().stream().map(UUID::toString).toList());
        resolved.put("timeoutSeconds", definition.timeoutSeconds());
        resolved.put(
                "environmentKeys",
                definition.config().environment().keySet().stream().sorted().toList());
        resolved.put("secretRefs", definition.config().secretRefs());
        return host.writeJson(resolved);
    }

    PipelineStageStatus fanoutStatus(List<PipelineStageRun> children) {
        if (children.stream().anyMatch(child -> child.status() == PipelineStageStatus.ABNORMAL)) {
            return PipelineStageStatus.ABNORMAL;
        }
        if (children.stream().anyMatch(child -> child.status() == PipelineStageStatus.FAILED)) {
            return PipelineStageStatus.FAILED;
        }
        if (children.stream().allMatch(child -> child.status() == PipelineStageStatus.CANCELLED)) {
            return PipelineStageStatus.CANCELLED;
        }
        if (children.stream()
                .allMatch(child -> child.status() == PipelineStageStatus.SUCCEEDED
                        || child.status() == PipelineStageStatus.SKIPPED)) {
            return PipelineStageStatus.SUCCEEDED;
        }
        return PipelineStageStatus.RUNNING;
    }

    String fanoutError(List<PipelineStageRun> children) {
        if (children.stream().anyMatch(child -> child.status() == PipelineStageStatus.ABNORMAL)) {
            return "SCRIPT_FANOUT_ABNORMAL";
        }
        return children.stream().anyMatch(child -> child.status() == PipelineStageStatus.FAILED)
                ? "SCRIPT_FANOUT_FAILED"
                : null;
    }
}
