package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.AgentSessionRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Standalone registry: the local agent row is the only authority. */
public final class LocalAgentSessionRegistry implements AgentSessionRegistry {

    private final AgentStore agents;

    public LocalAgentSessionRegistry(AgentStore agents) {
        this.agents = agents;
    }

    @Override
    public String ownerInstanceId() {
        return "local";
    }

    @Override
    public Optional<Registration> registerPending(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long revocationEpoch,
            Instant now,
            Duration lease) {
        Optional<AgentRecord> current = agents.findById(tenant, agent);
        if (current.isEmpty()
                || current.get().isRevoked()
                || agents.revocationEpoch(tenant, agent) != revocationEpoch) {
            return Optional.empty();
        }
        Route route = new Route(
                tenant, agent, sessionId, ownerInstanceId, 1, revocationEpoch, SessionState.PENDING, now.plus(lease));
        return Optional.of(new Registration(route, Optional.empty()));
    }

    @Override
    public boolean activate(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            Instant seenAt,
            String version,
            boolean runningCommandsAdvertised,
            Instant leaseUntil) {
        return agents.activateIfActive(tenant, agent, revocationEpoch, seenAt, version, runningCommandsAdvertised);
    }

    @Override
    public boolean heartbeat(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            Instant seenAt,
            Instant leaseUntil) {
        Optional<AgentRecord> current = agents.findById(tenant, agent);
        if (current.isEmpty()
                || current.get().isRevoked()
                || agents.revocationEpoch(tenant, agent) != revocationEpoch) {
            return false;
        }
        agents.markSeen(tenant, agent, seenAt);
        return true;
    }

    @Override
    public Optional<Route> findActive(TenantId tenant, AgentId agent, Instant now) {
        return Optional.empty();
    }

    @Override
    public void close(TenantId tenant, AgentId agent, String sessionId, String ownerInstanceId, long generation) {}

    @Override
    public void revoked(TenantId tenant, AgentId agent, String reason, Instant now) {}
}
