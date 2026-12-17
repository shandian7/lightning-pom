package com.lightningpom.core.command;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which command run this is: id, tenant, agent, actor, command id and optional script. */
public record CommandRunIdentity(
        UUID id, TenantId tenant, AgentId agent, String actor, String commandId, UUID scriptId) {}
