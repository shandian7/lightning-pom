package com.lightningpom.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One tenant's rule: what to watch, how loudly, who is responsible and which channels carry it. The owners and
 * channels are part of the row's value because both are written in the same transaction as the rule.
 */
public record AlertRule(
        UUID id,
        TenantId tenant,
        String name,
        AlertRuleType type,
        AlertSeverity severity,
        boolean enabled,
        AlertRuleParams params,
        int repeatMinutes,
        int resolveAfterClean,
        boolean notifyOnResolve,
        Instant silentUntil,
        List<UUID> ownerIds,
        List<UUID> channelIds,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt) {

    public static final int MIN_REPEAT_MINUTES = 5;
    public static final int MAX_REPEAT_MINUTES = 1_440;
    public static final int MAX_RESOLVE_AFTER_CLEAN = 10;
    public static final int MAX_OWNERS = 20;
    public static final int MAX_CHANNELS = 10;

    public AlertRule {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(params, "params");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (params.type() != type) {
            throw new IllegalArgumentException("the parameters describe " + params.type() + " but the rule is " + type);
        }
        if (repeatMinutes < MIN_REPEAT_MINUTES || repeatMinutes > MAX_REPEAT_MINUTES) {
            throw new IllegalArgumentException(
                    "repeatMinutes must be " + MIN_REPEAT_MINUTES + " to " + MAX_REPEAT_MINUTES);
        }
        if (resolveAfterClean < 1 || resolveAfterClean > MAX_RESOLVE_AFTER_CLEAN) {
            throw new IllegalArgumentException("resolveAfterClean must be 1 to " + MAX_RESOLVE_AFTER_CLEAN);
        }
        ownerIds = List.copyOf(ownerIds);
        channelIds = List.copyOf(channelIds);
        if (ownerIds.size() > MAX_OWNERS) {
            throw new IllegalArgumentException("a rule has at most " + MAX_OWNERS + " owners");
        }
        if (channelIds.size() > MAX_CHANNELS) {
            throw new IllegalArgumentException("a rule has at most " + MAX_CHANNELS + " channels");
        }
    }
}
