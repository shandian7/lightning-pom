package com.lightningpom.asset.client;

import com.lightningpom.protocol.ServiceRuntimeReport;

/**
 * The callback the broker makes for a runtime report an agent sent on its own: the tenant it belongs to and
 * the report itself.
 */
public record AgentSessionRuntimeReport(String tenant, ServiceRuntimeReport report) {}
