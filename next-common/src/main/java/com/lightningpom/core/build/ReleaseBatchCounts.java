package com.lightningpom.core.build;

/** Target and outcome counts of one release batch. */
public record ReleaseBatchCounts(int targetCount, int succeededCount, int failedCount) {}
