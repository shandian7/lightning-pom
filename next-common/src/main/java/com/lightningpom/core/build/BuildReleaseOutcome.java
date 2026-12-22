package com.lightningpom.core.build;

/** Delivered totals and failure fields of one release target row. */
public record BuildReleaseOutcome(int artifactCount, long artifactBytes, String failureReason, String failureDetail) {}
