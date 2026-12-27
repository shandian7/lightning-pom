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
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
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
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunPage;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineValidationResult;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.time.Instant;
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
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final PipelineDefinitionSupport support;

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
        this.features = features == null ? PipelineFeatures.disabled() : features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.support =
                new PipelineDefinitionSupport(store, runs, validator, graphValidator, revisionStore, this.features);
    }

    public PipelineDefinition create(Principal caller, TenantId tenant, PipelineDraft draft, Instant now) {
        return create(caller, tenant, draft, CREATE, now);
    }

    private PipelineDefinition create(
            Principal caller, TenantId tenant, PipelineDraft draft, String action, Instant now) {
        PipelineDefinition definition = support.prepareCreate(caller, tenant, draft, now);
        unitOfWork.run(() -> {
            store.createDefinition(definition);
            support.recordRevision(definition, null, now);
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
        PipelineDefinition updated = support.prepareUpdate(caller, tenant, id, draft, now);
        unitOfWork.run(() -> {
            if (!store.updateDefinition(updated)) {
                throw new PipelineNotFoundException("pipeline " + id + " not found");
            }
            support.recordRevision(updated, changeSummary, now);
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
        support.requireDefinition(tenant, id);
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
        return support.requireDefinition(tenant, id);
    }

    public void delete(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        support.requireDefinition(tenant, id);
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
        PipelineDefinition source = support.requireDefinition(tenant, id);
        PipelineDraft draft = PipelineDefinitionSupport.copyDraft(source, name);
        return create(caller, tenant, draft, COPY, now);
    }

    public PageResult<PipelineDefinitionSummary> list(
            Principal caller, TenantId tenant, String name, Boolean enabled, PageRequest page) {
        return support.list(caller, tenant, name, enabled, null, page);
    }

    public PageResult<PipelineDefinitionSummary> list(
            Principal caller, TenantId tenant, String name, Boolean enabled, Integer formatVersion, PageRequest page) {
        return support.list(caller, tenant, name, enabled, formatVersion, page);
    }

    PipelineDefinition viewForTemplate(TenantId tenant, UUID id) {
        return support.requireDefinition(tenant, id);
    }

    /** Also the seam a cross-tenant instantiation calls after binding its placeholders. */
    public PipelineDefinition createFromTemplate(Principal caller, TenantId tenant, PipelineDraft draft, Instant now) {
        return create(caller, tenant, draft, INSTANTIATE_TEMPLATE, now);
    }

    public PipelineDefinition view(Principal caller, TenantId tenant, UUID id) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        return support.requireDefinition(tenant, id);
    }

    public PipelineDefinition exportDefinition(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        PipelineDefinition definition = support.requireDefinition(tenant, id);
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
        support.requireDefinition(tenant, id);
        support.validateDraft(tenant, draft, id);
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
        PipelineDefinition current = support.requireDefinition(tenant, id);
        PipelineDraft draft = PipelineFormatUpgrader.upgrade(current);
        support.validateDraft(tenant, draft, id);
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
        return support.revisions(caller, tenant, id, beforeVersion, page);
    }

    public PipelineDefinitionRevision revision(Principal caller, TenantId tenant, UUID id, int version) {
        return support.revision(caller, tenant, id, version);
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
        support.requireDefinition(tenant, id);
        if (snapshot == null) {
            throw new StageRefInvalidException("revision snapshot is required");
        }
        String summary = changeSummary == null || changeSummary.isBlank()
                ? "restored revision " + snapshot.definitionVersion()
                : changeSummary;
        PipelineDraft draft = PipelineDefinitionSupport.restoreDraft(snapshot, name);
        return update(caller, tenant, id, draft, summary, RESTORE, now);
    }

    public PipelineRunPage history(Principal caller, TenantId tenant, UUID id, Long beforeRunNo, int limit) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINES, tenant);
        support.requireDefinition(tenant, id);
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
            support.requireDefinition(tenant, definitionId);
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("from must not be after to");
        }
        return runs.runPage(tenant.value(), definitionId, status, from, to, page);
    }

    void validateDraft(TenantId tenant, PipelineDraft draft, UUID currentDefinitionId) {
        support.validateDraft(tenant, draft, currentDefinitionId);
    }
}
