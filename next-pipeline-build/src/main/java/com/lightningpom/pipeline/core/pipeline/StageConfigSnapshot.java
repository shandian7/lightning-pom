package com.lightningpom.pipeline.core.pipeline;

/** The configuration version and the immutable config/resolved-config snapshots of one stage row. */
public record StageConfigSnapshot(int configVersion, String configJson, String resolvedConfigJson) {}
