package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * In-memory {@link AgentStore} for the use-case tests: rows live in a list, lookups are tenant-scoped, and the
 * bookkeeping writes are no-ops unless a test overrides the one it is about.
 */
class StubAgentStore implements AgentStore {

    final List<AgentRecord> agents = new ArrayList<>();

    StubAgentStore() {}

    StubAgentStore(AgentRecord... agents) {
        this.agents.addAll(List.of(agents));
    }

    void add(AgentRecord agent) {
        agents.add(agent);
    }

    void replace(AgentRecord agent) {
        agents.clear();
        agents.add(agent);
    }

    @Override
    public void save(AgentRecord agent) {
        agents.add(agent);
    }

    @Override
    public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
        return agents.stream()
                .filter(agent -> agent.tenant().equals(tenant) && agent.id().equals(id))
                .findFirst();
    }

    @Override
    public Optional<AgentRecord> findByName(TenantId tenant, String name) {
        return agents.stream()
                .filter(agent -> agent.tenant().equals(tenant) && agent.name().equals(name))
                .findFirst();
    }

    @Override
    public List<AgentRecord> list(TenantId tenant) {
        return agents.stream().filter(agent -> agent.tenant().equals(tenant)).toList();
    }

    @Override
    public List<AgentRecord> listRunners(TenantId tenant) {
        return List.of();
    }

    @Override
    public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

    @Override
    public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {}

    @Override
    public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {}

    @Override
    public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
        return false;
    }

    @Override
    public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
        return agents.stream()
                .filter(agent -> agent.publicKey().equals(publicKeyHex))
                .findFirst();
    }
}
