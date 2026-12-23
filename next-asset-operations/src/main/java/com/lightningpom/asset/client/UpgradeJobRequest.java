package com.lightningpom.asset.client;

import java.util.UUID;

/**
 * The body of one agent upgrade job request: the attempt, the versions it moves between and the package it
 * moves.
 *
 * <p>The fields are the ones the job ledger already holds, so the owning service writes its own row rather
 * than translating the caller's words into its own vocabulary.
 */
public record UpgradeJobRequest(
        String tenantId,
        String agentId,
        UUID jobId,
        String fromVersion,
        String toVersion,
        String packageName,
        String packageSha256) {}
