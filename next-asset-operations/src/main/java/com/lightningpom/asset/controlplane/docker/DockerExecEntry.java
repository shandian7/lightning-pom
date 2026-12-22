package com.lightningpom.asset.controlplane.docker;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.DockerExec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The mutable half; every field is guarded by this object's monitor. */
final class DockerExecEntry {

    final UUID id;
    final TenantId tenant;
    final AgentId agent;
    final String containerId;
    final List<DockerExecRegistry.Chunk> chunks = new ArrayList<>();
    long seq;
    long bytes;
    Integer exitCode;
    String failed;
    boolean running = true;
    Instant updatedAt;
    DockerExec handle;

    DockerExecEntry(UUID id, TenantId tenant, AgentId agent, String containerId, Instant now) {
        this.id = id;
        this.tenant = tenant;
        this.agent = agent;
        this.containerId = containerId;
        this.updatedAt = now;
    }

    boolean matches(TenantId tenant, AgentId agent, String containerId) {
        return this.tenant.equals(tenant) && this.agent.equals(agent) && this.containerId.equals(containerId);
    }
}
