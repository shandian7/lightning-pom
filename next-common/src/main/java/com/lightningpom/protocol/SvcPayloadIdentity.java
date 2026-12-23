package com.lightningpom.protocol;

/** Which service a definition payload names: service, agent, name and run mode. */
public record SvcPayloadIdentity(String serviceId, String agentId, String name, ServiceRunMode runMode) {}
