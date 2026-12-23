package com.lightningpom.observability.core.alert;

import java.time.Instant;

/** The rule's parameters, cadence and silence/notification switches. */
public record AlertRuleTrigger(
        boolean enabled,
        AlertRuleParams params,
        int repeatMinutes,
        int resolveAfterClean,
        boolean notifyOnResolve,
        Instant silentUntil) {}
