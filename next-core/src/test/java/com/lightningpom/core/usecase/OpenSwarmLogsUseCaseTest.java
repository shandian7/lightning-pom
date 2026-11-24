package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Opening one service's or task's log stream: the read permission, the request bounds and the machine lookup.
 *
 * <p>The listener is a stub here; what this layer owns is that the target and its id reach the gateway unchanged
 * and that a caller who may not read Docker never makes the machine open a stream.
 */
class OpenSwarmLogsUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000b1"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_300_000L);
    private static final Principal OPERATOR =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

    private final Gateway gateway = new Gateway();

    @Test
    void theTargetAndItsBoundsReachTheGatewayUnchanged() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);

        DockerLogStream stream =
                useCase.open(OPERATOR, TENANT, AGENT, SwarmLogTarget.SERVICE, "svc-1", 25, true, new Listening());

        assertEquals("SERVICE", gateway.target);
        assertEquals("svc-1", gateway.targetId);
        assertEquals(25, gateway.tail);
        assertEquals(true, gateway.follow);
        assertEquals(1, gateway.calls);
        stream.close();
    }

    @Test
    void aTaskTargetIsItsOwnRequest() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);
        useCase.open(OPERATOR, TENANT, AGENT, SwarmLogTarget.TASK, "task-1", 5, false, new Listening());
        assertEquals("TASK", gateway.target);
        assertEquals("task-1", gateway.targetId);
        assertEquals(false, gateway.follow);
    }

    @Test
    void aBadIdOrTailIsRefusedBeforeTheMachineIsAsked() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.open(
                        OPERATOR, TENANT, AGENT, SwarmLogTarget.SERVICE, "../svc", 5, false, new Listening()));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.open(
                        OPERATOR, TENANT, AGENT, SwarmLogTarget.SERVICE, "svc-1", 0, false, new Listening()));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.open(
                        OPERATOR, TENANT, AGENT, SwarmLogTarget.TASK, "task-1", 1001, false, new Listening()));
        assertEquals(0, gateway.calls, "no stream was opened for a request the record refuses");
    }

    @Test
    void anObserverMayNotReadAndNothingIsAsked() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);
        assertThrows(
                AuthorizationException.class,
                () -> useCase.open(
                        OBSERVER, TENANT, AGENT, SwarmLogTarget.SERVICE, "svc-1", 5, false, new Listening()));
        assertEquals(0, gateway.calls);
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheGateway() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);
        assertThrows(
                RuntimeException.class,
                () -> useCase.open(
                        OPERATOR,
                        TENANT,
                        new AgentId(UUID.randomUUID()),
                        SwarmLogTarget.SERVICE,
                        "svc-1",
                        5,
                        false,
                        new Listening()));
        assertEquals(0, gateway.calls);
    }

    /** A listener that ignores everything: this test asserts the request, not the delivery. */
    private static final class Listening implements DockerLogListener {
        @Override
        public void chunk(String text) {}

        @Override
        public void closed(DockerLogCloseReason reason) {}

        @Override
        public void failed(String reason) {}
    }

    private static final class Agents implements AgentStore {

        private final AgentRecord row = new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, null);

        @Override
        public void save(AgentRecord agent) {}

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return row.id().equals(id) ? Optional.of(row) : Optional.empty();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return List.of(row);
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
            return Optional.empty();
        }
    }

    private static final class Gateway implements DockerSwarmGateway {

        private int calls;
        private String target;
        private String targetId;
        private int tail;
        private boolean follow;

        @Override
        public DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent) {
            throw new AssertionError("the log test never lists nodes");
        }

        @Override
        public DockerListing<SwarmServicesResult.Service> services(AgentRecord agent) {
            throw new AssertionError("the log test never lists services");
        }

        @Override
        public DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent) {
            throw new AssertionError("the log test never lists tasks");
        }

        @Override
        public void changeService(
                AgentRecord agent,
                SwarmServiceAction action,
                String serviceId,
                String confirmName,
                String image,
                long version) {
            throw new AssertionError("the log test never changes a service");
        }

        @Override
        public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
            throw new AssertionError("the log test never upserts a service");
        }

        @Override
        public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
            throw new AssertionError("the log test never changes the cluster");
        }

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent,
                SwarmLogTarget target,
                String targetId,
                int tail,
                boolean follow,
                DockerLogListener listener) {
            calls++;
            this.target = target.name();
            this.targetId = targetId;
            this.tail = tail;
            this.follow = follow;
            return new DockerLogStream() {
                @Override
                public void close() {}
            };
        }
    }
}
