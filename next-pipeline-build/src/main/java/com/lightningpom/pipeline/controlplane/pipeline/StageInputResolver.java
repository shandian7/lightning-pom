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
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Resolves the inputs and execution target of one stage attempt: build configuration, script, release sources,
 * notification channel, sub-pipeline definition or approval settings. Extracted from the dispatcher so the
 * resolution branches stay small and independently readable.
 */
final class StageInputResolver {

    private final PipelineStageQueries stageQueries;
    private final PipelineArtifactStore artifactStore;
    private final BuildConfigStore buildConfigs;
    private final GitRepositoryStore repositories;
    private final ScriptStore scripts;
    private final PipelineStageDispatcher.Host host;

    StageInputResolver(
            PipelineStageQueries stageQueries,
            PipelineArtifactStore artifactStore,
            BuildConfigStore buildConfigs,
            GitRepositoryStore repositories,
            ScriptStore scripts,
            PipelineStageDispatcher.Host host) {
        this.stageQueries = stageQueries;
        this.artifactStore = artifactStore;
        this.buildConfigs = buildConfigs;
        this.repositories = repositories;
        this.scripts = scripts;
        this.host = host;
    }

    Resolved resolveGraph(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        try {
            return resolve(run, definition, existing);
        } catch (RuntimeException failure) {
            throw new PipelineExecutor.ReferenceGoneException(failure);
        }
    }

    Resolved resolve(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        PipelineStageConfig config = definition.config();
        Target target = new Target();
        switch (definition.kind()) {
            case BUILD -> resolveBuild(tenant, config, definition, target);
            case SCRIPT -> resolveScript(tenant, config, definition, target);
            case RELEASE -> resolveRelease(run, config, existing, tenant, target);
            case NOTIFY -> resolveNotify(run, config, target);
            case PIPELINE -> resolvePipeline(definition, target);
            case APPROVAL -> resolveApproval(config, target);
        }
        return target.toResolved(host.writeJson(target.resolved));
    }

    private void resolveBuild(
            TenantId tenant, PipelineStageConfig config, PipelineStageSnapshot definition, Target target) {
        BuildConfig build = buildConfigs
                .find(tenant, config.buildConfigId())
                .orElseThrow(() -> new IllegalStateException("build configuration is gone"));
        GitRepository repository = repositories
                .find(tenant, build.repositoryId())
                .orElseThrow(() -> new IllegalStateException("repository is gone"));
        target.resolved.put("buildConfigId", build.id().toString());
        target.resolved.put("repositoryId", repository.id().toString());
        target.resolved.put("ref", build.branch());
        target.resolved.put("svnDepth", repository.svnDepth());
        target.resolved.put(
                "commandSummary",
                build.type() + " commandChars="
                        + (build.buildCommand() == null
                                ? 0
                                : build.buildCommand().length()));
        target.resolved.put("artifactPaths", build.artifactPaths());
        target.resolved.put("environmentKeys", List.of());
        target.resolved.put("secretRefs", Map.of());
        target.resolved.put("timeoutSeconds", definition.timeoutSeconds());
        target.targetKind = PipelineTargetKind.RUNNER;
    }

    private void resolveScript(
            TenantId tenant, PipelineStageConfig config, PipelineStageSnapshot definition, Target target) {
        var script =
                scripts.find(tenant, config.scriptId()).orElseThrow(() -> new IllegalStateException("script is gone"));
        target.resolved.put("scriptId", script.id().toString());
        target.resolved.put("agentId", config.agentId().toString());
        target.resolved.put("kind", script.kind() == ScriptKind.ARGV ? "ARGV" : "SHELL");
        target.resolved.put("timeoutSeconds", definition.timeoutSeconds());
        target.resolved.put(
                "environmentKeys",
                config.environment().keySet().stream().sorted().toList());
        target.resolved.put("secretRefs", config.secretRefs());
        target.targetKind = PipelineTargetKind.AGENT;
        target.targetId = config.agentId();
    }

    private void resolveRelease(
            PipelineRun run,
            PipelineStageConfig config,
            List<PipelineStageRun> existing,
            TenantId tenant,
            Target target) {
        List<ReleaseSource> releaseSources = collectReleaseSources(run, config, existing, tenant);
        if (releaseSources.isEmpty()) {
            throw new PipelineExecutor.UpstreamNotBuiltException();
        }
        target.resolved.put("upstreamStageKeys", config.upstreams());
        target.resolved.put(
                "buildRuns",
                releaseSources.stream()
                        .map(source -> source.buildRunId().toString())
                        .toList());
        target.resolved.put(
                "artifactRoots",
                releaseSources.stream()
                        .flatMap(source -> source.artifacts().stream())
                        .map(PipelineArtifactIndex::artifactRoot)
                        .toList());
        target.resolved.put("targets", config.targets());
        target.resolved.put("preScriptId", config.preScriptId());
        target.resolved.put("postScriptId", config.postScriptId());
        ReleaseSource first = releaseSources.getFirst();
        target.upstreamStageRunId = first.upstreamStageRunId();
        target.buildRunId = first.buildRunId();
        target.configId = first.configId();
        target.releaseSources.addAll(releaseSources);
    }

    private List<ReleaseSource> collectReleaseSources(
            PipelineRun run, PipelineStageConfig config, List<PipelineStageRun> existing, TenantId tenant) {
        List<ReleaseSource> releaseSources = new ArrayList<>();
        for (String upstreamKey : config.upstreams()) {
            int sourcesBefore = releaseSources.size();
            PipelineStageRun upstream = existing.stream()
                    .filter(stage -> stage.stageKey().equals(upstreamKey))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("upstream stage did not run"));
            List<PipelineStageRun> sourceStages = sourceStagesOf(run, upstream);
            if (sourceStages.isEmpty()) {
                throw new PipelineExecutor.UpstreamNotBuiltException();
            }
            collectReleaseSource(releaseSources, run, tenant, upstreamKey, sourceStages);
            if (releaseSources.size() == sourcesBefore) {
                throw new PipelineExecutor.UpstreamNotBuiltException();
            }
        }
        return releaseSources;
    }

    private List<PipelineStageRun> sourceStagesOf(PipelineRun run, PipelineStageRun upstream) {
        boolean v2Aggregate =
                run.execution().definitionFormatVersion() == 2 && upstream.rowRole() == PipelineStageRowRole.AGGREGATE;
        if (!v2Aggregate) {
            return List.of(upstream);
        }
        List<PipelineStageRun> all = stageQueries.stages(run.tenantId(), run.id());
        List<PipelineStageRun> instances = all.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && upstream.id().equals(stage.execution().parentStageRunId()))
                .toList();
        List<PipelineStageRun> sourceStages = new ArrayList<>();
        if (instances.isEmpty()) {
            addAttemptsOf(all, upstream.id(), upstream.currentAttempt(), sourceStages);
        } else {
            for (PipelineStageRun instance : instances) {
                addAttemptsOf(all, instance.id(), instance.currentAttempt(), sourceStages);
            }
        }
        return sourceStages;
    }

    private static void addAttemptsOf(
            List<PipelineStageRun> all, UUID aggregateId, int attempt, List<PipelineStageRun> out) {
        all.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                        && aggregateId.equals(stage.aggregateStageRunId())
                        && stage.currentAttempt() == attempt)
                .forEach(out::add);
    }

    private void collectReleaseSource(
            List<ReleaseSource> releaseSources,
            PipelineRun run,
            TenantId tenant,
            String upstreamKey,
            List<PipelineStageRun> sourceStages) {
        for (PipelineStageRun sourceStage : sourceStages) {
            if (sourceStage.status() != PipelineStageStatus.SUCCEEDED || sourceStage.buildRunId() == null) {
                continue;
            }
            List<PipelineArtifactIndex> artifacts = artifactStore.artifacts(run.tenantId(), run.id()).stream()
                    .filter(index -> index.stageRunId().equals(sourceStage.id()))
                    .toList();
            if (artifacts.isEmpty()) {
                continue;
            }
            UUID upstreamConfigId = buildConfigs
                    .find(tenant, upstreamBuildConfig(run, sourceStage))
                    .orElseThrow()
                    .id();
            releaseSources.add(new ReleaseSource(
                    upstreamKey, sourceStage.id(), sourceStage.buildRunId(), upstreamConfigId, artifacts));
        }
    }

    private void resolveNotify(PipelineRun run, PipelineStageConfig config, Target target) {
        target.resolved.put("channelId", config.channelId().toString());
        target.resolved.put("templateId", config.templateId());
        target.resolved.put("variables", config.variables());
        target.resolved.put(
                "deliveryFailureAffectsRun", host.definitionSnapshot(run).deliveryFailureAffectsRun());
        target.targetKind = PipelineTargetKind.CHANNEL;
        target.targetId = config.channelId();
    }

    private void resolvePipeline(PipelineStageSnapshot definition, Target target) {
        PipelineSubPipeline pipeline = definition.orchestration().pipeline();
        target.resolved.put("definitionId", pipeline.definitionId());
        target.resolved.put("version", pipeline.version());
        target.resolved.put("mode", pipeline.mode().name());
        target.resolved.put("cancelChildren", pipeline.cancelChildren());
    }

    private void resolveApproval(PipelineStageConfig config, Target target) {
        target.resolved.put(
                "approverIds", config.approverIds().stream().map(UUID::toString).toList());
        target.resolved.put("timeoutSeconds", config.approvalTimeoutSeconds());
        target.resolved.put("timeoutAction", config.approvalTimeoutAction());
    }

    private UUID upstreamBuildConfig(PipelineRun run, PipelineStageRun upstream) {
        PipelineStageSnapshot definition = host.definition(run, upstream);
        return definition == null ? null : definition.config().buildConfigId();
    }

    private static final class Target {
        private final Map<String, Object> resolved = new LinkedHashMap<>();
        private PipelineTargetKind targetKind;
        private UUID targetId;
        private UUID upstreamStageRunId;
        private UUID buildRunId;
        private UUID configId;
        private final List<ReleaseSource> releaseSources = new ArrayList<>();

        private Resolved toResolved(String json) {
            return new Resolved(json, targetKind, targetId, upstreamStageRunId, buildRunId, configId, releaseSources);
        }
    }
}
