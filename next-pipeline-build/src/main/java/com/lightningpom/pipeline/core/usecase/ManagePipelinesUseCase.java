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
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.port.UnitOfWork;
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
import com.lightningpom.pipeline.core.pipeline.PipelineFormatUpgrader;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineRunPage;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineValidationResult;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Definition lifecycle and the OBSERVER-safe list/history reads. */
public final class ManagePipelinesUseCase {

    public static final Action ACTION = Action.MANAGE_PIPELINES;
    public static final String CREATE = "pipeline.create";
    public static final String UPDATE = "pipeline.update";
    public static final String DELETE = "pipeline.delete";
    public static final String COPY = "pipeline.copy";
    public static final String INSTANTIATE_TEMPLATE = "pipeline.template.instantiate";
    public static final String VALIDATE = "pipeline.validate";
    public static final String UPGRADE = "pipeline.graph.upgrade";
    public static final String RESTORE = "pipeline.revision.restore";
    public static final String IMPORT = "pipeline.import";
    public static final String EXPORT = "pipeline.export";

    private final PipelineDefinitionStore store;
    private final PipelineRunQueries runs;
    private final PipelineValidator validator;
    private final PipelineGraphValidator graphValidator;
    private final PipelineDefinitionRevisionStore revisionStore;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePipelinesUseCase(
            PipelineDefinitionStore store,
            PipelineRunQueries runs,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this(
                store,
                runs,
                validator,
                new PipelineGraphValidator(validator, store, PipelineFeatures.disabled()),
                audit,
                unitOfWork,
                PipelineFeatures.disabled());
    }

    public ManagePipelinesUseCase(
            PipelineDefinitionStore store,
            PipelineRunQueries runs,
            PipelineValidator validator,
            PipelineGraphValidator graphValidator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PipelineFeatures features) {
        this(store, runs, validator, graphValidator, audit, unitOfWork, features, null);
    }

    public ManagePipelinesUseCase(
            PipelineDefinitionStore store,
            PipelineRunQueries runs,
            PipelineValidator validator,
            PipelineGraphValidator graphValidator,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PipelineFeatures features,
            PipelineDefinitionRevisionStore revisionStore) {
        this.store = store;
        this.runs = runs;
        this.validator = validator;
        this.graphValidator = graphValidator;
        this.revisionStore = revisionStore;
        this.features = features == null ? PipelineFeatures.disabled() : features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public PipelineDefinition create(Principal caller, TenantId tenant, PipelineDraft draft, Instant now) {
        return create(caller, tenant, draft, CREATE, now);
    }

    private PipelineDefinition create(
            Principal caller, TenantId tenant, PipelineDraft draft, String action, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireName(draft);
        UUID definitionId = UUID.randomUUID();
        List<PipelineStageDefinition> stages = stages(tenant.value(), definitionId, draft.stages(), now);
        validateDraft(tenant, draft, null);
        requireAvailableName(tenant, draft.name(), null);
        PipelineDefinition definition = new PipelineDefinition(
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
        unitOfWork.run(() -> {
            store.createDefinition(definition);
            recordRevision(definition, null, now);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    action,
                    AuditTargets.PIPELINE + definition.id(),
                    AuditDetails.of("definitionId", definition.id().toString(), "name", definition.name()),
                    now));
            return null;
        });
        return definition;
    }

    public PipelineDefinition importDefinition(Principal caller, TenantId tenant, PipelineDraft draft, Instant now) {
        PipelineDraft disabledDraft =
                new PipelineDraft(draft.name(), draft.description(), false, draft.stages(), draft.options());
        return create(caller, tenant, disabledDraft, IMPORT, now);
    }

    public PipelineDefinition update(Principal caller, TenantId tenant, UUID id, PipelineDraft draft, Instant now) {
        return update(caller, tenant, id, draft, null, now);
    }

    private PipelineDefinition update(
            Principal caller, TenantId tenant, UUID id, PipelineDraft draft, String changeSummary, Instant now) {
        return update(caller, tenant, id, draft, changeSummary, UPDATE, now);
    }

    private PipelineDefinition update(
            Principal caller,
            TenantId tenant,
            UUID id,
            PipelineDraft draft,
            String changeSummary,
            String action,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        PipelineDefinition current = requireDefinition(tenant, id);
        requireName(draft);
        if (current.options().formatVersion() == 2 && draft.options().formatVersion() != 2) {
            throw new PipelineFormatUnsupportedException("v2 definitions cannot be downgraded");
        }
        List<PipelineStageDefinition> stages = stages(tenant.value(), id, draft.stages(), now);
        validateDraft(tenant, draft, id);
        requireAvailableName(tenant, draft.name(), id);
        if (runs.activeRun(tenant.value(), id).isPresent()
                && (!sameStages(current.stages(), stages) || !current.options().equals(draft.options()))) {
            throw new PipelineConflictException("an active run only permits name and description edits", null);
        }
        PipelineDefinition updated = new PipelineDefinition(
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
        unitOfWork.run(() -> {
            if (!store.updateDefinition(updated)) {
                throw new PipelineNotFoundException("pipeline " + id + " not found");
            }
            recordRevision(updated, changeSummary, now);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    action,
                    AuditTargets.PIPELINE + id,
                    AuditDetails.of("definitionId", id.toString(), "version", updated.definitionVersion()),
                    now));
            return null;
        });
        return updated;
    }

    public PipelineDefinition setEnabled(Principal caller, TenantId tenant, UUID id, boolean enabled, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireDefinition(tenant, id);
        unitOfWork.run(() -> {
            if (!store.setDefinitionEnabled(tenant.value(), id, enabled, now)) {
                throw new PipelineNotFoundException("pipeline " + id + " not found");
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    UPDATE,
                    AuditTargets.PIPELINE + id,
                    AuditDetails.of("definitionId", id.toString(), "enabled", enabled),
                    now));
            return null;
        });
        return requireDefinition(tenant, id);
    }

    public void delete(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireDefinition(tenant, id);
        unitOfWork.run(() -> {
            if (!store.softDeleteDefinition(tenant.value(), id, now)) {
                if (store.findDefinition(tenant.value(), id).isEmpty()) {
                    throw new PipelineNotFoundException("pipeline " + id + " not found");
                }
                PipelineRun active = runs.activeRun(tenant.value(), id).orElse(null);
                throw new PipelineConflictException("pipeline has an active run", active == null ? null : active.id());
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    DELETE,
                    AuditTargets.PIPELINE + id,
                    AuditDetails.of("definitionId", id.toString()),
                    now));
            return null;
        });
    }

    public PipelineDefinition copy(Principal caller, TenantId tenant, UUID id, String name, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        PipelineDefinition source = requireDefinition(tenant, id);
        PipelineDraft draft = new PipelineDraft(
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
        return create(caller, tenant, draft, COPY, now);
    }

    public PageResult<PipelineDefinitionSummary> list(
            Principal caller, TenantId tenant, String name, Boolean enabled, PageRequest page) {
        return list(caller, tenant, name, enabled, null, page);
    }

    public PageResult<PipelineDefinitionSummary> list(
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

    PipelineDefinition viewForTemplate(TenantId tenant, UUID id) {
        return requireDefinition(tenant, id);
    }

    /** Also the seam a cross-tenant instantiation calls after binding its placeholders. */
    public PipelineDefinition createFromTemplate(Principal caller, TenantId tenant, PipelineDraft draft, Instant now) {
        return create(caller, tenant, draft, INSTANTIATE_TEMPLATE, now);
    }

    public PipelineDefinition view(Principal caller, TenantId tenant, UUID id) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        return requireDefinition(tenant, id);
    }

    public PipelineDefinition exportDefinition(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        PipelineDefinition definition = requireDefinition(tenant, id);
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    EXPORT,
                    AuditTargets.PIPELINE + id,
                    AuditDetails.of(
                            "definitionId",
                            id.toString(),
                            "format",
                            definition.options().formatVersion()),
                    now));
            return null;
        });
        return definition;
    }

    public PipelineValidationResult validate(
            Principal caller, TenantId tenant, UUID id, PipelineDraft draft, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireDefinition(tenant, id);
        requireName(draft);
        validateDraft(tenant, draft, id);
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    VALIDATE,
                    AuditTargets.PIPELINE + id,
                    AuditDetails.of(
                            "definitionId",
                            id.toString(),
                            "format",
                            draft.options().formatVersion()),
                    now));
            return null;
        });
        return PipelineValidationResult.valid(draft.options().formatVersion());
    }

    public PipelineDraft upgradeFormat(Principal caller, TenantId tenant, UUID id, int toVersion, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        if (toVersion != 2) {
            throw new PipelineFormatUnsupportedException("only upgrade to formatVersion=2 is supported");
        }
        features.requireDefinition(2);
        PipelineDefinition current = requireDefinition(tenant, id);
        PipelineDraft draft = PipelineFormatUpgrader.upgrade(current);
        validateDraft(tenant, draft, id);
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    UPGRADE,
                    AuditTargets.PIPELINE + id,
                    AuditDetails.of("definitionId", id.toString(), "from", 1, "to", 2),
                    now));
            return null;
        });
        return draft;
    }

    public PageResult<PipelineDefinitionRevision> revisions(
            Principal caller, TenantId tenant, UUID id, Long beforeVersion, PageRequest page) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        requireDefinition(tenant, id);
        PipelineDefinitionRevisionStore revisions = requireRevisionStore();
        List<PipelineDefinitionRevision> rows =
                revisions.revisions(tenant.value(), id, beforeVersion, page.size(), page.offset());
        return PageResult.of(rows, revisions.count(tenant.value(), id, beforeVersion), page);
    }

    public PipelineDefinitionRevision revision(Principal caller, TenantId tenant, UUID id, int version) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        requireDefinition(tenant, id);
        return requireRevisionStore()
                .find(tenant.value(), id, version)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline revision " + version + " not found"));
    }

    public PipelineDefinition restore(
            Principal caller,
            TenantId tenant,
            UUID id,
            PipelineDefinitionSnapshot snapshot,
            String name,
            String changeSummary,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireDefinition(tenant, id);
        if (snapshot == null) {
            throw new StageRefInvalidException("revision snapshot is required");
        }
        String summary = changeSummary == null || changeSummary.isBlank()
                ? "restored revision " + snapshot.definitionVersion()
                : changeSummary;
        PipelineDraft draft = new PipelineDraft(
                name == null || name.isBlank() ? snapshot.name() : name,
                snapshot.description(),
                snapshot.enabled(),
                snapshot.stages().stream().map(PipelineDraft.Stage::from).toList(),
                snapshot.options());
        return update(caller, tenant, id, draft, summary, RESTORE, now);
    }

    public PipelineRunPage history(Principal caller, TenantId tenant, UUID id, Long beforeRunNo, int limit) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINES, tenant);
        requireDefinition(tenant, id);
        if (limit < 1 || limit > 200) {
            throw new IllegalArgumentException("limit must be between 1 and 200");
        }
        return runs.runHistory(tenant.value(), id, beforeRunNo, limit);
    }

    /** Tenant-wide run listing for the v2 root route. An OBSERVER may call it; the controller masks ids. */
    public PageResult<PipelineRun> runs(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            PipelineRunStatus status,
            Instant from,
            Instant to,
            PageRequest page) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINES, tenant);
        if (definitionId != null) {
            requireDefinition(tenant, definitionId);
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("from must not be after to");
        }
        return runs.runPage(tenant.value(), definitionId, status, from, to, page);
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

    private PipelineDefinitionRevisionStore requireRevisionStore() {
        if (revisionStore == null) {
            throw new PipelineConflictException("pipeline revisions are not configured", null);
        }
        return revisionStore;
    }

    private void recordRevision(PipelineDefinition definition, String changeSummary, Instant now) {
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

    private PipelineDefinition requireDefinition(TenantId tenant, UUID id) {
        return store.findDefinition(tenant.value(), id)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline " + id + " not found"));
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
