package com.lightningpom.core.port;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** The authoritative owner and generation of each agent websocket. */
public interface AgentSessionRegistry {

    enum SessionState {
        PENDING,
        ACTIVE,
        REVOKED,
        CLOSED
    }

    record Route(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            SessionState state,
            Instant leaseUntil) {}

    record Registration(Route route, Optional<Route> previous) {}

    String ownerInstanceId();

    Optional<Registration> registerPending(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long revocationEpoch,
            Instant now,
            Duration lease);

    boolean activate(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            Instant seenAt,
            String version,
            boolean runningCommandsAdvertised,
            Instant leaseUntil);

    boolean heartbeat(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            Instant seenAt,
            Instant leaseUntil);

    Optional<Route> findActive(TenantId tenant, AgentId agent, Instant now);

    void close(TenantId tenant, AgentId agent, String sessionId, String ownerInstanceId, long generation);

    void revoked(TenantId tenant, AgentId agent, String reason, Instant now);
}
