package com.lightningpom.asset.core.service;

import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which service definition this is: identity, tenant, agent and name. */
public record ServiceIdentity(UUID id, TenantId tenant, UUID agentId, String name) {}
