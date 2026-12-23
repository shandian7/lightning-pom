package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One transition, with the value and threshold that produced it and the instance that evaluated it. This is
 * the table an operator reads after the fact; it is deliberately not the audit chain.
 */
public record AlertEvent(
        UUID id,
        TenantId tenant,
        UUID ruleId,
        String targetKey,
        AlertEventState state,
        String value,
        String threshold,
        boolean dataUntrusted,
        Instant evaluatedAt,
        String evaluatorInstance) {

    public AlertEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(ruleId, "ruleId");
        Objects.requireNonNull(targetKey, "targetKey");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(evaluatedAt, "evaluatedAt");
        Objects.requireNonNull(evaluatorInstance, "evaluatorInstance");
    }
}
