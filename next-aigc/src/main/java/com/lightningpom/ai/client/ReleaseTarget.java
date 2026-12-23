package com.lightningpom.ai.client;

import java.util.UUID;

/**
 * One place a release is published to: the agent, the registered root, the path under it, and whether an
 * existing file at that path is replaced.
 */
public record ReleaseTarget(UUID targetAgentId, String rootId, String targetPath, boolean replaceExisting) {}
