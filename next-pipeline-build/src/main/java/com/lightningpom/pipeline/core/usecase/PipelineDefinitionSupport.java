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
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSummary;
import com.lightningpom.pipeline.core.pipeline.PipelineDraft;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The validation, mapping and read-projection work behind {@link ManagePipelinesUseCase}: draft staging, revision
 * recording and the summary projections, with the audit and transaction boundaries staying in the use case.
 */
final class PipelineDefinitionSupport {

    private final PipelineDefinitionStore store;
    private final PipelineRunQueries runs;
    private final PipelineValidator validator;
    private final PipelineGraphValidator graphValidator;
    private final PipelineDefinitionRevisionStore revisionStore;
    private final PipelineFeatures features;

    PipelineDefinitionSupport(
            PipelineDefinitionStore store,
            PipelineRunQueries runs,
            PipelineValidator validator,
            PipelineGraphValidator graphValidator,
            PipelineDefinitionRevisionStore revisionStore,
            PipelineFeatures features) {
        this.store = store;
        this.runs = runs;
        this.validator = validator;
        this.graphValidator = graphValidator;
        this.revisionStore = revisionStore;
        this.features = features;
    }

    PipelineDefinition prepareCreate(Principal caller, TenantId tenant, PipelineDraft draft, Instant now) {
        RoleBasedAuthorizer.require(caller, ManagePipelinesUseCase.ACTION, tenant);
        requireName(draft);
        UUID definitionId = UUID.randomUUID();
        List<PipelineStageDefinition> stages = stages(tenant.value(), definitionId, draft.stages(), now);
        validateDraft(tenant, draft, null);
        requireAvailableName(tenant, draft.name(), null);
        return new PipelineDefinition(
                definitionId,
                tenant.value(),
                draft.name().trim(),
                draft.description(),
                draft.enabled(),
                1,
                1,
                caller.id(),
                now,
                caller.id(),
                now,
                null,
                stages,
                draft.options());
    }

    PipelineDefinition prepareUpdate(Principal caller, TenantId tenant, UUID id, PipelineDraft draft, Instant now) {
        RoleBasedAuthorizer.require(caller, ManagePipelinesUseCase.ACTION, tenant);
        PipelineDefinition current = requireDefinition(tenant, id);
        requireName(draft);
        if (current.options().formatVersion() == 2 && draft.options().formatVersion() != 2) {
            throw new com.lightningpom.core.pipeline.PipelineFormatUnsupportedException(
                    "v2 definitions cannot be downgraded");
        }
        List<PipelineStageDefinition> stages = stages(tenant.value(), id, draft.stages(), now);
        validateDraft(tenant, draft, id);
        requireAvailableName(tenant, draft.name(), id);
        if (runs.activeRun(tenant.value(), id).isPresent()
                && (!sameStages(current.stages(), stages) || !current.options().equals(draft.options()))) {
            throw new PipelineConflictException("an active run only permits name and description edits", null);
        }
        return new PipelineDefinition(
                current.id(),
                current.tenantId(),
                draft.name().trim(),
                draft.description(),
                draft.enabled(),
                current.definitionVersion() + 1,
                current.nextRunNo(),
                current.createdBy(),
                current.createdAt(),
                caller.id(),
                now,
                null,
                stages,
                draft.options());
    }

    void validateDraft(TenantId tenant, PipelineDraft draft, UUID currentDefinitionId) {
        int formatVersion = draft.options().formatVersion();
        features.requireDefinition(formatVersion);
        if (formatVersion == 2) {
            graphValidator.validate(tenant, draft, currentDefinitionId);
        } else {
            validator.validateDefinitions(
                    tenant,
                    stages(
                            tenant.value(),
                            currentDefinitionId == null ? UUID.randomUUID() : currentDefinitionId,
                            draft.stages(),
                            Instant.EPOCH));
        }
    }

    void recordRevision(PipelineDefinition definition, String changeSummary, Instant now) {
        if (revisionStore == null) {
            return;
        }
        String json = PipelineJson.writeSnapshot(PipelineDefinitionSnapshot.ofAll(definition));
        if (json.getBytes(StandardCharsets.UTF_8).length > 4 * 1024 * 1024) {
            throw new PipelineLimitExceededException("definition revision exceeds 4 MiB");
        }
        revisionStore.create(new PipelineDefinitionRevision(
                definition.tenantId(),
                definition.id(),
                definition.definitionVersion(),
                json,
                changeSummary,
                definition.updatedBy(),
                now));
        revisionStore.deleteOlderThan(definition.tenantId(), definition.id(), now.minus(Duration.ofDays(365)));
        revisionStore.deleteExcess(definition.tenantId(), definition.id(), 100);
    }

    PipelineDefinition requireDefinition(TenantId tenant, UUID id) {
        return store.findDefinition(tenant.value(), id)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline " + id + " not found"));
    }

    PipelineDefinitionRevisionStore requireRevisionStore() {
        if (revisionStore == null) {
            throw new PipelineConflictException("pipeline revisions are not configured", null);
        }
        return revisionStore;
    }

    PageResult<PipelineDefinitionSummary> list(
            Principal caller, TenantId tenant, String name, Boolean enabled, Integer formatVersion, PageRequest page) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINES, tenant);
        if (formatVersion != null) {
            features.requireDefinition(formatVersion);
        }
        List<PipelineDefinition> rows =
                store.definitions(tenant.value(), name, enabled, formatVersion, page.size(), page.offset());
        List<PipelineDefinitionSummary> summaries = rows.stream()
                .map(definition -> {
                    PipelineRun active = runs.activeRun(definition.tenantId(), definition.id())
                            .orElse(null);
                    PipelineRun last =
                            runs.runHistory(definition.tenantId(), definition.id(), null, 1).records().stream()
                                    .findFirst()
                                    .orElse(null);
                    return new PipelineDefinitionSummary(
                            definition.id(),
                            definition.name(),
                            definition.enabled(),
                            definition.definitionVersion(),
                            last == null ? null : last.status(),
                            active == null ? null : active.id(),
                            last == null ? null : last.createdAt(),
                            definition.updatedAt(),
                            definition.options().formatVersion(),
                            definition.options().maxParallelStages());
                })
                .toList();
        return PageResult.of(summaries, store.countDefinitions(tenant.value(), name, enabled, formatVersion), page);
    }

    PageResult<PipelineDefinitionRevision> revisions(
            Principal caller, TenantId tenant, UUID id, Long beforeVersion, PageRequest page) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        requireDefinition(tenant, id);
        PipelineDefinitionRevisionStore revisions = requireRevisionStore();
        List<PipelineDefinitionRevision> rows =
                revisions.revisions(tenant.value(), id, beforeVersion, page.size(), page.offset());
        return PageResult.of(rows, revisions.count(tenant.value(), id, beforeVersion), page);
    }

    PipelineDefinitionRevision revision(Principal caller, TenantId tenant, UUID id, int version) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        requireDefinition(tenant, id);
        return requireRevisionStore()
                .find(tenant.value(), id, version)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline revision " + version + " not found"));
    }

    static PipelineDraft copyDraft(PipelineDefinition source, String name) {
        return new PipelineDraft(
                name,
                source.description(),
                source.enabled(),
                source.stages().stream()
                        .map(stage -> new PipelineDraft.Stage(
                                stage.stageKey(),
                                stage.kind(),
                                stage.positionIndex(),
                                stage.configVersion(),
                                stage.config(),
                                stage.configJson(),
                                stage.failurePolicy(),
                                stage.runIf(),
                                stage.timeoutSeconds(),
                                stage.enabled(),
                                stage.parallelGroup(),
                                stage.dependsOn(),
                                stage.orchestration()))
                        .toList(),
                source.options());
    }

    static PipelineDraft restoreDraft(PipelineDefinitionSnapshot snapshot, String name) {
        return new PipelineDraft(
                name == null || name.isBlank() ? snapshot.name() : name,
                snapshot.description(),
                snapshot.enabled(),
                snapshot.stages().stream().map(PipelineDraft.Stage::from).toList(),
                snapshot.options());
    }

    private void requireAvailableName(TenantId tenant, String name, UUID excluding) {
        PipelineDefinition existing =
                store.findDefinitionByName(tenant.value(), name.trim()).orElse(null);
        if (existing != null && !existing.id().equals(excluding)) {
            throw new PipelineNameTakenException("pipeline name is already used");
        }
    }

    private static void requireName(PipelineDraft draft) {
        if (draft == null
                || draft.name() == null
                || draft.name().isBlank()
                || draft.name().trim().length() > 64) {
            throw new StageRefInvalidException("pipeline name is required and at most 64 characters");
        }
        if (draft.description() != null && draft.description().length() > 512) {
            throw new StageRefInvalidException("pipeline description is at most 512 characters");
        }
    }

    private static List<PipelineStageDefinition> stages(
            UUID tenantId, UUID definitionId, List<PipelineDraft.Stage> input, Instant now) {
        if (input == null) {
            return List.of();
        }
        List<PipelineStageDefinition> out = new ArrayList<>(input.size());
        for (PipelineDraft.Stage stage : input) {
            if (stage.configJson() == null
                    || stage.configJson().getBytes(StandardCharsets.UTF_8).length
                            > PipelineValidator.MAX_CONFIG_BYTES) {
                throw new StageRefInvalidException("stage config_json exceeds 16 KiB");
            }
            out.add(new PipelineStageDefinition(
                    UUID.randomUUID(),
                    tenantId,
                    definitionId,
                    stage.stageKey(),
                    stage.kind(),
                    stage.positionIndex(),
                    stage.configVersion(),
                    stage.config(),
                    stage.configJson(),
                    stage.failurePolicy() == null ? PipelineFailurePolicy.STOP : stage.failurePolicy(),
                    stage.runIf() == null
                            ? (stage.kind() == PipelineStageKind.NOTIFY
                                    ? PipelineRunIf.ALWAYS
                                    : PipelineRunIf.ON_SUCCESS)
                            : stage.runIf(),
                    stage.timeoutSeconds(),
                    stage.enabled(),
                    stage.parallelGroup(),
                    now,
                    now,
                    stage.dependsOn(),
                    stage.orchestration()));
        }
        return List.copyOf(out);
    }

    private static boolean sameStages(List<PipelineStageDefinition> left, List<PipelineStageDefinition> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int index = 0; index < left.size(); index++) {
            PipelineStageDefinition a = left.get(index);
            PipelineStageDefinition b = right.get(index);
            if (!a.stageKey().equals(b.stageKey())
                    || a.kind() != b.kind()
                    || a.positionIndex() != b.positionIndex()
                    || a.configVersion() != b.configVersion()
                    || !a.config().equals(b.config())
                    || a.failurePolicy() != b.failurePolicy()
                    || a.runIf() != b.runIf()
                    || a.timeoutSeconds() != b.timeoutSeconds()
                    || a.enabled() != b.enabled()
                    || !Objects.equals(a.parallelGroup(), b.parallelGroup())
                    || !a.dependsOn().equals(b.dependsOn())
                    || !a.orchestration().equals(b.orchestration())) {
                return false;
            }
        }
        return true;
    }
}
