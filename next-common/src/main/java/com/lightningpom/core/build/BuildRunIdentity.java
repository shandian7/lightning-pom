package com.lightningpom.core.build;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which build run this is: id, tenant, config, run number, status and runner. */
public record BuildRunIdentity(
        UUID id, TenantId tenant, UUID configId, long buildNo, BuildRunStatus status, AgentId runnerId) {}
