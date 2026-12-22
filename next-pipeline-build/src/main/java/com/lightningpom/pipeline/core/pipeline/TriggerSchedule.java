package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;

/** The schedule/webhook configuration and the last/next firing bookkeeping of one trigger. */
public record TriggerSchedule(
        String cronExpression,
        String timezone,
        SealedSecret secret,
        boolean enabled,
        Instant nextFireAt,
        Instant lastFiredAt,
        Instant lastMissedAt,
        int minIntervalSeconds) {}
