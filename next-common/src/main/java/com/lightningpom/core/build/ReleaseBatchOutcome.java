package com.lightningpom.core.build;

import java.time.Instant;

/** Delivered totals, failure fields and finish instant of one release batch. */
public record ReleaseBatchOutcome(
        int artifactCount, long artifactBytes, String failureReason, String failureDetail, Instant finishedAt) {}
