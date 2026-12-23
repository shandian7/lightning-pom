package com.lightningpom.ai.controlplane.ai;

/** Aggregate counters for one user request, not one model round. */
public record ToolChatAudit(
        int modelRounds, int toolCalls, int toolFailures, boolean cancelled, int responseChars, long elapsedMillis) {}
