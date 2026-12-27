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
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.CronSchedule;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Configuration and secret rotation for tenant-scoped pipeline triggers. */
public final class ManagePipelineTriggersUseCase {

    public static final String CREATE = "pipeline.trigger.create";
    public static final String UPDATE = "pipeline.trigger.update";
    public static final String DELETE = "pipeline.trigger.delete";

    private final PipelineDefinitionQueries definitions;
    private final PipelineTriggerStore triggers;
    private final BuildHookCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SecureRandom random = new SecureRandom();

    public ManagePipelineTriggersUseCase(
            PipelineTriggerStore triggers,
            PipelineDefinitionQueries definitions,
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

    /**
     * The v2 resource-style create. Unlike the PUT upserts it refuses an existing kind: a POST that silently
     * rewrote a schedule would make a duplicated client retry look like a successful create.
     */
    public TriggerConfiguration create(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            PipelineTriggerKind kind,
            String cronExpression,
            String timezone,
            Boolean enabled,
            Integer minIntervalSeconds,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINE_TRIGGERS, tenant);
        require(tenant, definitionId);
        boolean exists =
                triggers.triggers(tenant.value(), definitionId).stream().anyMatch(trigger -> trigger.kind() == kind);
        if (exists) {
            throw new PipelineTriggerConflictException(
                    "pipeline " + kind.name().toLowerCase(Locale.ROOT) + " trigger already exists");
        }
        int interval = minIntervalSeconds == null ? 0 : minIntervalSeconds;
        boolean on = enabled == null || enabled;
        if (kind == PipelineTriggerKind.CRON) {
            if (cronExpression == null || cronExpression.isBlank() || timezone == null || timezone.isBlank()) {
                throw new StageRefInvalidException("a cron trigger requires cronExpression and timezone");
            }
            return cron(caller, tenant, definitionId, cronExpression, timezone, on, interval, now);
        }
        if ((cronExpression != null && !cronExpression.isBlank()) || (timezone != null && !timezone.isBlank())) {
            throw new StageRefInvalidException("a hook trigger does not take cronExpression or timezone");
        }
        return hook(caller, tenant, definitionId, on, interval, now);
    }

    /**
     * The v2 PATCH: only the fields present are rewritten, and the caller's {@code expectedUpdatedAt} is the
     * row version it read. A stale write is a 409, not a silent last-write-wins.
     */
    public PipelineTrigger update(
            Principal caller,
            TenantId tenant,
            UUID triggerId,
            Boolean enabled,
            String cronExpression,
            String timezone,
            Instant expectedUpdatedAt,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINE_TRIGGERS, tenant);
        if (expectedUpdatedAt == null) {
            throw new StageRefInvalidException("expectedUpdatedAtEpochMillis is required for an update");
        }
        PipelineTrigger current = requireTrigger(tenant, triggerId);
        boolean nextEnabled = enabled == null ? current.enabled() : enabled;
        final String effectiveCron;
        final String effectiveZone;
        final Instant nextFire;
        if (current.kind() == PipelineTriggerKind.CRON) {
            effectiveCron = cronExpression == null || cronExpression.isBlank()
                    ? current.cronExpression()
                    : cronExpression.trim();
            String requestedZone = timezone == null || timezone.isBlank() ? current.timezone() : timezone;
            ZoneId zone;
            try {
                zone = ZoneId.of(requestedZone);
            } catch (DateTimeException _) {
                throw new StageRefInvalidException("timezone must be a valid IANA zone");
            }
            effectiveZone = zone.getId();
            try {
                nextFire = CronSchedule.parse(effectiveCron).nextAfter(now, zone);
            } catch (IllegalArgumentException | IllegalStateException invalid) {
                throw new StageRefInvalidException("cron expression is invalid: " + invalid.getMessage());
            }
        } else {
            if ((cronExpression != null && !cronExpression.isBlank()) || (timezone != null && !timezone.isBlank())) {
                throw new StageRefInvalidException("a hook trigger does not take cronExpression or timezone");
            }
            effectiveCron = null;
            effectiveZone = null;
            nextFire = null;
        }
        unitOfWork.run(() -> {
            boolean changed = current.kind() == PipelineTriggerKind.CRON
                    ? triggers.updateCron(
                            tenant.value(),
                            triggerId,
                            effectiveCron,
                            effectiveZone,
                            nextEnabled,
                            nextFire,
                            expectedUpdatedAt,
                            now)
                    : triggers.updateHookEnabled(tenant.value(), triggerId, nextEnabled, expectedUpdatedAt, now);
            if (!changed) {
                throw new PipelineTriggerConflictException("pipeline trigger changed concurrently");
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    UPDATE,
                    AuditTargets.PIPELINE + current.definitionId(),
                    AuditDetails.of(
                            "definitionId", current.definitionId().toString(),
                            "kind", current.kind().name(),
                            "enabled", nextEnabled),
                    now));
            return null;
        });
        return requireTrigger(tenant, triggerId);
    }

    /** The v2 DELETE by trigger id; the run history is not touched. */
    public void deleteById(Principal caller, TenantId tenant, UUID triggerId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINE_TRIGGERS, tenant);
        PipelineTrigger current = requireTrigger(tenant, triggerId);
        unitOfWork.run(() -> {
            if (!triggers.deleteById(tenant.value(), triggerId)) {
                throw new PipelineTriggerConflictException("pipeline trigger changed concurrently");
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    DELETE,
                    AuditTargets.PIPELINE + current.definitionId(),
                    AuditDetails.of(
                            "definitionId",
                            current.definitionId().toString(),
                            "kind",
                            current.kind().name()),
                    now));
            return null;
        });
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
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINE_TRIGGERS, tenant);
        require(tenant, definitionId);
        requireInterval(minIntervalSeconds);
        ZoneId zone;
        try {
            zone = ZoneId.of(timezone);
        } catch (DateTimeException _) {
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
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINE_TRIGGERS, tenant);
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
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINE_TRIGGERS, tenant);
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
        RoleBasedAuthorizer.require(caller, Action.MANAGE_PIPELINE_TRIGGERS, tenant);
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

    private PipelineTrigger requireTrigger(TenantId tenant, UUID triggerId) {
        return triggers.find(tenant.value(), triggerId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline trigger not found"));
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
