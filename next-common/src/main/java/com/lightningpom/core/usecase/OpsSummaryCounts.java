package com.lightningpom.core.usecase;

/** Member and agent counts of one tenant operations summary. */
public record OpsSummaryCounts(
        int members,
        int activeOwners,
        int cannotSignIn,
        int owingPasswordChange,
        int agents,
        int revokedAgents,
        int staleAgents,
        int neverSeenAgents,
        int heartbeatStaleAgents) {}
