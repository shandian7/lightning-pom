package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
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
 * The three Swarm read surfaces: one machine's nodes, services and tasks.
 *
 * <p>The listing is the gateway's answer untouched, including the truncation flag - the operator has to be
 * able to tell "the cluster runs two services" from "the frame could only carry two". The scope is the machine
 * lookup every other Docker entry point shares, so an unknown id, a revoked row and a runner row each answer
 * their own refusal before the gateway is asked.
 *
 * <p>The action is the Docker one, so an observer is refused here exactly as it is refused for a container
 * list: a node list is the same read of the same machine's runtime.
 */
class ListSwarmUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f3"));
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final AgentId AGENT = AgentId.random();

    private final Agents agents = new Agents(agent(SubjectKind.AGENT, null));
    private final Gateway gateway = new Gateway();

    @Test
    void theThreeListsReturnWhatTheEngineAnsweredAndSayWhetherItWasCut() {
        assertEquals(
                "edge-1",
                new ListSwarmNodesUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertEquals(
                "nginx:1.27",
                new ListSwarmServicesUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .image());
        assertEquals(
                "web.1",
                new ListSwarmTasksUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertTrue(new ListSwarmTasksUseCase(agents, gateway)
                .list(OPERATOR, TENANT, AGENT)
                .truncated());
        assertEquals(4, gateway.calls, "the tasks read ran twice: once for the row, once for the flag");
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheGatewayIsAsked() {
        assertThrows(
                AgentUnreachableException.class,
                () -> new ListSwarmNodesUseCase(agents, gateway).list(OPERATOR, TENANT, AgentId.random()));
        assertEquals(0, gateway.calls);
    }

    @Test
    void aRevokedMachineAndARunnerRowAreRefused() {
        agents.row = agent(SubjectKind.AGENT, NOW);
        assertThrows(
                AgentUnreachableException.class,
                () -> new ListSwarmServicesUseCase(agents, gateway).list(OPERATOR, TENANT, AGENT));

        agents.row = agent(SubjectKind.RUNNER, null);
        assertThrows(
                AgentNotDispatchableException.class,
                () -> new ListSwarmTasksUseCase(agents, gateway).list(OPERATOR, TENANT, AGENT));
    }

    @Test
    void theObserverCannotReadTheCluster() {
        assertThrows(
                AuthorizationException.class,
                () -> new ListSwarmNodesUseCase(agents, gateway).list(OBSERVER, TENANT, AGENT));
        assertEquals(0, gateway.calls);
    }

    private static AgentRecord agent(SubjectKind kind, Instant revokedAt) {
        return new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, revokedAt, kind);
    }

    private static final class Agents implements AgentStore {

        private AgentRecord row;

        Agents(AgentRecord row) {
            this.row = row;
        }

        @Override
        public void save(AgentRecord agent) {
            row = agent;
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return row != null && row.id().equals(id) ? Optional.of(row) : Optional.empty();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return row != null && row.name().equals(name) ? Optional.of(row) : Optional.empty();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return row == null ? List.of() : List.of(row);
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

    /** A gateway that answers from fixed rows and counts which list was asked for. */
    private static final class Gateway implements DockerSwarmGateway {

        private int calls;

        @Override
        public DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent) {
            calls++;
            return new DockerListing<>(
                    List.of(new SwarmNodesResult.Node(
                            "node-1", "edge-1", "10.0.0.1:2377", "READY", "MANAGER", "ACTIVE")),
                    false);
        }

        @Override
        public DockerListing<SwarmServicesResult.Service> services(AgentRecord agent) {
            calls++;
            return new DockerListing<>(
                    List.of(new SwarmServicesResult.Service("svc-1", "web", "nginx:1.27", "REPLICATED", 3)), false);
        }

        @Override
        public DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent) {
            calls++;
            return new DockerListing<>(
                    List.of(new SwarmTasksResult.Task("task-1", "web.1", "svc-1", "node-1", "RUNNING", "RUNNING")),
                    true);
        }

        @Override
        public void changeService(
                AgentRecord agent,
                SwarmServiceAction action,
                String serviceId,
                String confirmName,
                String image,
                long version) {
            throw new AssertionError("the read-face test never changes a service");
        }

        @Override
        public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
            throw new AssertionError("the read-face test never upserts a service");
        }

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent,
                SwarmLogTarget target,
                String targetId,
                int tail,
                boolean follow,
                DockerLogListener listener) {
            throw new AssertionError("the read-face test never streams logs");
        }

        @Override
        public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
            throw new AssertionError("the read-face test never changes the cluster");
        }
    }
}
