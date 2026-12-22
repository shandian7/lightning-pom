package com.lightningpom.core.port;

/** Session/generation, state and priority of one session task. */
public record TaskLeaseInfo(String sessionId, long generation, AgentSessionTaskStore.State state, int priority) {}
