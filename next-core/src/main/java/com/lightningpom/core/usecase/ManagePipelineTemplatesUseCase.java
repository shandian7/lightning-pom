package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDraft;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineNameTakenException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineTemplate;
import com.lightningpom.core.pipeline.PipelineTemplateStore;
import com.lightningpom.core.pipeline.PipelineValidator;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Tenant-local template lifecycle and definition instantiation. */
public final class ManagePipelineTemplatesUseCase {

    public static final String CREATE = "pipeline.template.create";
    public static final String UPDATE = "pipeline.template.update";
    public static final String DELETE = "pipeline.template.delete";

    private final PipelineTemplateStore templates;
    private final ManagePipelinesUseCase definitions;
    private final PipelineValidator validator;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePipelineTemplatesUseCase(
            PipelineTemplateStore templates,
            ManagePipelinesUseCase definitions,
            PipelineValidator validator,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.templates = templates;
        this.definitions = definitions;
        this.validator = validator;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public PipelineTemplate create(
            Principal caller,
            TenantId tenant,
            String name,
            String description,
            List<PipelineStageSnapshot> stages,
            Instant now) {
        return create(caller, tenant, name, description, stages, PipelineDefinitionOptions.v1Defaults(), now);
    }

    public PipelineTemplate create(
            Principal caller,
            TenantId tenant,
            String name,
            String description,
            List<PipelineStageSnapshot> stages,
            PipelineDefinitionOptions options,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        requireName(name, description);
        validateStages(tenant, name, stages, options);
        requireAvailableName(tenant, name, null);
        PipelineTemplate template = new PipelineTemplate(
                UUID.randomUUID(),
                tenant.value(),
                name.trim(),
                description,
                1,
                stages,
                caller.id(),
                caller.id(),
                now,
                now,
                null,
                options);
        unitOfWork.run(() -> {
            templates.create(template);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    CREATE,
                    AuditTargets.PIPELINE_TEMPLATE + template.id(),
                    AuditDetails.of("templateId", template.id().toString(), "name", template.name(), "version", 1),
                    now));
            return null;
        });
        return template;
    }

    public PipelineTemplate saveFromDefinition(
            Principal caller, TenantId tenant, UUID definitionId, String name, String description, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        PipelineDefinition definition = definitions.viewForTemplate(tenant, definitionId);
        List<PipelineStageSnapshot> stages = definition.stages().stream()
                .map(stage -> new PipelineStageSnapshot(
                        stage.stageKey(),
                        stage.kind(),
                        stage.positionIndex(),
                        stage.configVersion(),
                        stage.config(),
                        stage.failurePolicy(),
                        stage.runIf(),
                        stage.timeoutSeconds(),
                        stage.enabled(),
                        stage.parallelGroup(),
                        stage.dependsOn(),
                        stage.orchestration()))
                .toList();
        return create(
                caller,
                tenant,
                name,
                description == null ? definition.description() : description,
                stages,
                definition.options(),
                now);
    }

    public PipelineTemplate update(
            Principal caller,
            TenantId tenant,
            UUID templateId,
            long expectedVersion,
            String name,
            String description,
            List<PipelineStageSnapshot> stages,
            Instant now) {
        return update(
                caller,
                tenant,
                templateId,
                expectedVersion,
                name,
                description,
                stages,
                PipelineDefinitionOptions.v1Defaults(),
                now);
    }

    public PipelineTemplate update(
            Principal caller,
            TenantId tenant,
            UUID templateId,
            long expectedVersion,
            String name,
            String description,
            List<PipelineStageSnapshot> stages,
            PipelineDefinitionOptions options,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        PipelineTemplate current = require(tenant, templateId);
        requireName(name, description);
        validateStages(tenant, name, stages, options);
        requireAvailableName(tenant, name, templateId);
        if (current.templateVersion() != expectedVersion) {
            throw new PipelineConflictException("template version conflict", null);
        }
        PipelineTemplate updated = new PipelineTemplate(
                current.id(),
                current.tenantId(),
                name.trim(),
                description,
                current.templateVersion() + 1,
                stages,
                current.createdBy(),
                caller.id(),
                current.createdAt(),
                now,
                null,
                options);
        unitOfWork.run(() -> {
            if (!templates.update(updated, expectedVersion)) {
                throw new PipelineConflictException("template version conflict", null);
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    UPDATE,
                    AuditTargets.PIPELINE_TEMPLATE + templateId,
                    AuditDetails.of("templateId", templateId.toString(), "version", updated.templateVersion()),
                    now));
            return null;
        });
        return updated;
    }

    public void delete(Principal caller, TenantId tenant, UUID templateId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        require(tenant, templateId);
        unitOfWork.run(() -> {
            if (!templates.softDelete(tenant.value(), templateId, now)) {
                throw new PipelineNotFoundException("pipeline template " + templateId + " not found");
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    DELETE,
                    AuditTargets.PIPELINE_TEMPLATE + templateId,
                    AuditDetails.of("templateId", templateId.toString()),
                    now));
            return null;
        });
    }

    public PipelineTemplate view(Principal caller, TenantId tenant, UUID templateId) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        return require(tenant, templateId);
    }

    public PageResult<PipelineTemplate> list(Principal caller, TenantId tenant, String name, PageRequest page) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        List<PipelineTemplate> rows = templates.templates(tenant.value(), name, page.size(), page.offset());
        return PageResult.of(rows, templates.countTemplates(tenant.value(), name), page);
    }

    public PipelineDefinition instantiate(
            Principal caller,
            TenantId tenant,
            UUID templateId,
            String name,
            String description,
            Boolean enabled,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        PipelineTemplate template = require(tenant, templateId);
        PipelineDraft draft = new PipelineDraft(
                name,
                description == null ? template.description() : description,
                enabled == null || enabled,
                template.stages().stream()
                        .map(stage -> new PipelineDraft.Stage(
                                stage.stageKey(),
                                stage.kind(),
                                stage.positionIndex(),
                                stage.configVersion(),
                                stage.config(),
                                PipelineJson.writeConfig(stage.config()),
                                stage.failurePolicy(),
                                stage.runIf(),
                                stage.timeoutSeconds(),
                                stage.enabled(),
                                stage.parallelGroup(),
                                stage.dependsOn(),
                                stage.orchestration()))
                        .toList(),
                template.options());
        return definitions.createFromTemplate(caller, tenant, draft, now);
    }

    private PipelineTemplate require(TenantId tenant, UUID templateId) {
        return templates
                .find(tenant.value(), templateId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template " + templateId + " not found"));
    }

    private void validateStages(
            TenantId tenant, String name, List<PipelineStageSnapshot> stages, PipelineDefinitionOptions options) {
        int limit = options.formatVersion() == 2
                ? com.lightningpom.core.pipeline.PipelineGraphValidator.MAX_SNAPSHOT_BYTES
                : PipelineValidator.MAX_SNAPSHOT_BYTES;
        if (stages == null || PipelineJson.writeStages(stages).getBytes(StandardCharsets.UTF_8).length > limit) {
            throw new StageRefInvalidException("template stages are required and exceed the snapshot limit");
        }
        PipelineDraft draft = new PipelineDraft(
                name,
                "",
                true,
                stages.stream()
                        .map(stage -> new PipelineDraft.Stage(
                                stage.stageKey(),
                                stage.kind(),
                                stage.positionIndex(),
                                stage.configVersion(),
                                stage.config(),
                                PipelineJson.writeConfig(stage.config()),
                                stage.failurePolicy(),
                                stage.runIf(),
                                stage.timeoutSeconds(),
                                stage.enabled(),
                                stage.parallelGroup(),
                                stage.dependsOn(),
                                stage.orchestration()))
                        .toList(),
                options);
        definitions.validateDraft(tenant, draft, null);
    }

    private void requireAvailableName(TenantId tenant, String name, UUID excluding) {
        PipelineTemplate existing =
                templates.findByName(tenant.value(), name.trim()).orElse(null);
        if (existing != null && !existing.id().equals(excluding)) {
            throw new PipelineNameTakenException("pipeline template name is already used");
        }
    }

    private static void requireName(String name, String description) {
        if (name == null || name.isBlank() || name.trim().length() > 64) {
            throw new StageRefInvalidException("template name is required and at most 64 characters");
        }
        if (description != null && description.length() > 512) {
            throw new StageRefInvalidException("template description is at most 512 characters");
        }
    }
}
