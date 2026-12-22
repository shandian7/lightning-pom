package com.lightningpom.observability.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertRuleNotFoundException;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleOwners;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertSeverity;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Replaces a rule's name, type, parameters, owners, channels and flags; identity and creation stay put. */
public final class UpdateAlertRuleUseCase {

    public static final Action ACTION = Action.MANAGE_ALERTS;

    public static final String VERB = "alert.rule.update";

    private final AlertRuleStore rules;
    private final AlertRuleOwners owners;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public UpdateAlertRuleUseCase(
            AlertRuleStore rules, AlertRuleOwners owners, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.rules = rules;
        this.owners = owners;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public AlertRule update(
            Principal caller,
            TenantId tenant,
            UUID id,
            String name,
            AlertSeverity severity,
            boolean enabled,
            boolean notifyOnResolve,
            AlertRuleOwners.Values input,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertRule existing = rules.find(tenant, id).orElseThrow(() -> new AlertRuleNotFoundException("no such rule"));
        String normalized = AlertRuleNames.require(name);
        owners.require(tenant, input.ownerIds(), input.channelIds());
        AlertRule updated = new AlertRule(
                existing.id(),
                existing.tenant(),
                normalized,
                input.params().type(),
                severity,
                enabled,
                input.params(),
                input.repeatMinutes(),
                input.resolveAfterClean(),
                notifyOnResolve,
                existing.silentUntil(),
                List.copyOf(input.ownerIds()),
                List.copyOf(input.channelIds()),
                existing.createdBy(),
                existing.createdAt(),
                caller.id(),
                now);
        String detail =
                AuditDetails.of("name", normalized, "kind", updated.type().name(), "result", "updated");
        boolean moved = unitOfWork.run(() -> {
            if (!rules.updateIfUnchanged(updated, existing.updatedAt())) {
                return false;
            }
            audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.ALERT_RULE + updated.id(), detail, now));
            return true;
        });
        if (!moved) {
            throw new IllegalStateException("this alert rule changed while the edit was being saved");
        }
        return updated;
    }
}
