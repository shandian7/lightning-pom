package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * What the evaluator last concluded for one rule/target pair. The row is current state, not history; the
 * history is {@link AlertEvent}.
 */
public record AlertState(
        TenantId tenant,
        UUID ruleId,
        String targetKey,
        AlertStateValue state,
        Instant since,
        String lastValue,
        String lastThreshold,
        boolean dataUntrusted,
        Instant lastEvaluatedAt,
        String lastEvaluator,
        int consecutiveClean) {

    public AlertState {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(ruleId, "ruleId");
        Objects.requireNonNull(targetKey, "targetKey");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(since, "since");
        Objects.requireNonNull(lastEvaluatedAt, "lastEvaluatedAt");
        Objects.requireNonNull(lastEvaluator, "lastEvaluator");
        if (consecutiveClean < 0) {
            throw new IllegalArgumentException("consecutiveClean must not be negative");
        }
    }
}
