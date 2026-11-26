package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.CronSchedule;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTrigger;
import com.lightningpom.core.pipeline.PipelineTriggerKind;
import com.lightningpom.core.pipeline.PipelineTriggerStore;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/** Configuration and secret rotation for tenant-scoped pipeline triggers. */
public final class ManagePipelineTriggersUseCase {

    public static final String CREATE = "pipeline.trigger.create";
    public static final String UPDATE = "pipeline.trigger.update";
    public static final String DELETE = "pipeline.trigger.delete";

    private final PipelineStore definitions;
    private final PipelineTriggerStore triggers;
    private final BuildHookCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SecureRandom random = new SecureRandom();

    public ManagePipelineTriggersUseCase(
            PipelineTriggerStore triggers,
            PipelineStore definitions,
            BuildHookCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.triggers = triggers;
        this.definitions = definitions;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public List<PipelineTrigger> view(Principal caller, TenantId tenant, UUID definitionId) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        require(tenant, definitionId);
        return triggers.triggers(tenant.value(), definitionId);
    }

    public TriggerConfiguration cron(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            String cronExpression,
            String timezone,
            boolean enabled,
            int minIntervalSeconds,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        require(tenant, definitionId);
        requireInterval(minIntervalSeconds);
        ZoneId zone;
        try {
            zone = ZoneId.of(timezone);
        } catch (DateTimeException invalid) {
            throw new StageRefInvalidException("timezone must be a valid IANA zone");
        }
        Instant next;
        try {
            next = CronSchedule.parse(cronExpression).nextAfter(now, zone);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw new StageRefInvalidException("cron expression is invalid: " + invalid.getMessage());
        }
        boolean existed = triggers.triggers(tenant.value(), definitionId).stream()
                .anyMatch(trigger -> trigger.kind() == PipelineTriggerKind.CRON);
        unitOfWork.run(() -> {
            triggers.upsertCron(
                    tenant.value(),
                    definitionId,
                    cronExpression.trim(),
                    zone.getId(),
                    enabled,
                    minIntervalSeconds,
                    next,
                    now);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    existed ? UPDATE : CREATE,
                    AuditTargets.PIPELINE + definitionId,
                    AuditDetails.of("definitionId", definitionId.toString(), "kind", "CRON", "enabled", enabled),
                    now));
            return null;
        });
        return new TriggerConfiguration(require(tenant, definitionId, PipelineTriggerKind.CRON), null);
    }

    public TriggerConfiguration hook(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            boolean enabled,
            int minIntervalSeconds,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        require(tenant, definitionId);
        requireInterval(minIntervalSeconds);
        PipelineTrigger existing = triggers.triggers(tenant.value(), definitionId).stream()
                .filter(trigger -> trigger.kind() == PipelineTriggerKind.HOOK)
                .findFirst()
                .orElse(null);
        String secret = existing == null ? generateSecret() : null;
        unitOfWork.run(() -> {
            triggers.upsertHook(
                    tenant.value(),
                    definitionId,
                    enabled,
                    minIntervalSeconds,
                    secret == null ? null : cipher.seal(secret),
                    now);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    existing == null ? CREATE : UPDATE,
                    AuditTargets.PIPELINE + definitionId,
                    AuditDetails.of("definitionId", definitionId.toString(), "kind", "HOOK", "enabled", enabled),
                    now));
            return null;
        });
        return new TriggerConfiguration(require(tenant, definitionId, PipelineTriggerKind.HOOK), secret);
    }

    public TriggerConfiguration rotateHook(Principal caller, TenantId tenant, UUID definitionId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        require(tenant, definitionId);
        PipelineTrigger trigger = require(tenant, definitionId, PipelineTriggerKind.HOOK);
        String secret = generateSecret();
        unitOfWork.run(() -> {
            if (!triggers.rotateHookSecret(tenant.value(), trigger.id(), cipher.seal(secret), now)) {
                throw new PipelineNotFoundException("pipeline hook not found");
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    UPDATE,
                    AuditTargets.PIPELINE + definitionId,
                    AuditDetails.of(
                            "definitionId", definitionId.toString(), "kind", "HOOK", "result", "secret-rotated"),
                    now));
            return null;
        });
        return new TriggerConfiguration(require(tenant, definitionId, PipelineTriggerKind.HOOK), secret);
    }

    public void delete(Principal caller, TenantId tenant, UUID definitionId, PipelineTriggerKind kind, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINES, tenant);
        require(tenant, definitionId);
        unitOfWork.run(() -> {
            triggers.delete(tenant.value(), definitionId, kind);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    DELETE,
                    AuditTargets.PIPELINE + definitionId,
                    AuditDetails.of("definitionId", definitionId.toString(), "kind", kind.name()),
                    now));
            return null;
        });
    }

    private PipelineDefinition require(TenantId tenant, UUID definitionId) {
        return definitions
                .findDefinition(tenant.value(), definitionId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline " + definitionId + " not found"));
    }

    private PipelineTrigger require(TenantId tenant, UUID definitionId, PipelineTriggerKind kind) {
        return triggers.triggers(tenant.value(), definitionId).stream()
                .filter(trigger -> trigger.kind() == kind)
                .findFirst()
                .orElseThrow(() -> new PipelineNotFoundException("pipeline trigger not found"));
    }

    private static void requireInterval(int seconds) {
        if (seconds < 0 || seconds > 86400) {
            throw new StageRefInvalidException("minIntervalSeconds must be between 0 and 86400");
        }
    }

    private String generateSecret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record TriggerConfiguration(PipelineTrigger trigger, String secret) {}
}
