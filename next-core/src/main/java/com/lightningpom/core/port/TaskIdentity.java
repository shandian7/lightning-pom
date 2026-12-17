package com.lightningpom.core.port;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which task this is: agent, type and origin/target instance of one session task. */
public record TaskIdentity(
        UUID id,
        TenantId tenant,
        AgentId agent,
        AgentSessionTaskStore.Type type,
        String originInstanceId,
        String targetInstanceId) {}
