package com.lightningpom.agent;

/** Service-manager and log-quota settings of one agent process. */
public record AgentService(String serviceManager, String serviceManagerPrefix, long serviceLogQuotaBytes) {}
