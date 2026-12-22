package com.lightningpom.observability.controlplane.api.groups;

import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import java.util.List;
import java.util.UUID;

/** Grouped fields for the alert rule view. */
public final class AlertRuleViewGroups {

    private AlertRuleViewGroups() {}

    public record RuleViewIdentity(UUID id, String name, AlertRuleType type, AlertSeverity severity, boolean enabled) {}

    public record RuleViewPolicy(
            AlertRuleParams params,
            int repeatMinutes,
            int resolveAfterClean,
            boolean notifyOnResolve,
            Long silentUntilEpochMillis) {}

    public record RuleViewAudience(List<UUID> ownerUserIds, List<UUID> channelIds) {}

    public record RuleViewAudit(
            String createdBy, long createdAtEpochMillis, String updatedBy, long updatedAtEpochMillis) {}
}
