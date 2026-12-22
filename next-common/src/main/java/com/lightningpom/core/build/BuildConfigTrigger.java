package com.lightningpom.core.build;

/** Schedule and new-commit filter of one build configuration. */
public record BuildConfigTrigger(String scheduleCron, boolean newCommitOnly) {}
