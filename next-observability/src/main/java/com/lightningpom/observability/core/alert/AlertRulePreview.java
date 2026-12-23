package com.lightningpom.observability.core.alert;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A dry run: what the shared predicates answer for one rule right now, with nothing written. */
public record AlertRulePreview(
        UUID ruleId, Instant evaluatedAt, boolean complete, List<AlertPredicates.Candidate> candidates) {

    public AlertRulePreview {
        candidates = List.copyOf(candidates);
    }
}
