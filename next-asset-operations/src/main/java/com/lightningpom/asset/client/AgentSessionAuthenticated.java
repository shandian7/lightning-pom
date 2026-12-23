package com.lightningpom.asset.client;

/**
 * The callback the broker makes when an agent has proved who it is: the tenant it belongs to and the machine
 * it is.
 */
public record AgentSessionAuthenticated(String tenant, String agentId) {}
