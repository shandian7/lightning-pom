package com.lightningpom.observability.core.alert;

import java.time.Instant;

/** Creation and update audit fields of one rule. */
public record AlertRuleAudit(String createdBy, Instant createdAt, String updatedBy, Instant updatedAt) {}
