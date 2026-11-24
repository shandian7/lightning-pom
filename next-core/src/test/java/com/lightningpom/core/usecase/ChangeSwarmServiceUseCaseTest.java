package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The Swarm service writes: one verb per action, audited after the engine accepted, and no row for a refusal.
 *
 * <p>Two claims are worth the test. First, the verb table is written out rather than read from {@code verb()}:
 * asserting against the function under test would pass while REMOVE and IMAGE_UPDATE were swapped. Second, the
 * confirmation echo never reaches the chain: it is an intent the agent checked, not a result an operator reads
 * back, so a detail that carried it would be a second truth about the same event.
 */
class ChangeSwarmServiceUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e1"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000e2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_100_000L);
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

    private static final Map<SwarmServiceAction, String> EXPECTED_VERBS = Map.of(
            SwarmServiceAction.REMOVE, "docker.swarm.service.remove",
            SwarmServiceAction.IMAGE_UPDATE, "docker.swarm.service.image_update");

    @Test
    void everyActionWritesItsOwnVerbAndOnlyTheServiceItTouched() {
        for (SwarmServiceAction action : SwarmServiceAction.values()) {
            if (action.isCluster()) {
                continue;
            }
            RecordingAudit audit = new RecordingAudit();
            RecordingGateway gateway = new RecordingGateway();
            ChangeSwarmServiceUseCase useCase =
                    new ChangeSwarmServiceUseCase(new Agents(), gateway, audit, NoTransactionUnitOfWork.INSTANCE);

            useCase.change(
                    OWNER,
                    TENANT,
                    AGENT,
                    action,
                    "svc-1",
                    action == SwarmServiceAction.REMOVE ? "web" : null,
                    action == SwarmServiceAction.IMAGE_UPDATE ? "nginx:1.27" : null,
                    7L,
                    NOW);

            assertEquals(1, audit.events.size());
            AuditEvent event = audit.events.getFirst();
            assertEquals(EXPECTED_VERBS.get(action), event.action());
            assertEquals("agent/" + AGENT, event.target());
            assertEquals("svc-1", valueOf(event.detail(), "service"));
            assertEquals(1, gateway.calls, "the engine was asked exactly once");
            assertEquals(action, gateway.action);
            assertEquals("svc-1", gateway.serviceId);
            assertEquals(7L, gateway.version);
            assertFalse(event.detail().contains("confirm"), "the confirmation echo is an intent, not a chain result");
        }
    }

    @Test
    void theEchoAndImageAreArgumentsNotChainContent() {
        RecordingAudit audit = new RecordingAudit();
        ChangeSwarmServiceUseCase useCase = new ChangeSwarmServiceUseCase(
                new Agents(), new RecordingGateway(), audit, NoTransactionUnitOfWork.INSTANCE);
        useCase.change(OWNER, TENANT, AGENT, SwarmServiceAction.IMAGE_UPDATE, "svc-1", null, "nginx:1.27", 7L, NOW);
        assertEquals("nginx:1.27", valueOf(audit.events.getFirst().detail(), "image"));
        assertEquals("7", valueOf(audit.events.getFirst().detail(), "version"));
    }

    @Test
    void anObserverCannotChangeAServiceAndNothingReachesTheEngine() {
        RecordingGateway gateway = new RecordingGateway();
        ChangeSwarmServiceUseCase useCase = new ChangeSwarmServiceUseCase(
                new Agents(), gateway, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        assertThrows(
                AuthorizationException.class,
                () -> useCase.change(
                        OBSERVER, TENANT, AGENT, SwarmServiceAction.REMOVE, "svc-1", "web", null, 0L, NOW));
        assertEquals(0, gateway.calls, "no frame was sent for a caller who may not manage the cluster's services");
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheEngine() {
        RecordingGateway gateway = new RecordingGateway();
        ChangeSwarmServiceUseCase useCase = new ChangeSwarmServiceUseCase(
                new Agents(), gateway, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        assertThrows(
                RuntimeException.class,
                () -> useCase.change(
                        OWNER,
                        TENANT,
                        new AgentId(UUID.randomUUID()),
                        SwarmServiceAction.REMOVE,
                        "svc-1",
                        "web",
                        null,
                        0L,
                        NOW));
        assertEquals(0, gateway.calls, "no engine was asked about a machine this tenant does not have");
    }

    @Test
    void theActionIsTheNewTwoLevelOneNotTheContainerOne() {
        assertEquals(Action.MANAGE_DOCKER_SWARM_SERVICE, ChangeSwarmServiceUseCase.ACTION);
    }

    @Test
    void aFailedAppendCountsAGapButKeepsTheChange() {
        AuditGapCounter gaps = new AuditGapCounter();
        RecordingGateway gateway = new RecordingGateway();
        ChangeSwarmServiceUseCase useCase =
                new ChangeSwarmServiceUseCase(new Agents(), gateway, new RecordingAudit(), broken(), gaps);
        useCase.change(OWNER, TENANT, AGENT, SwarmServiceAction.REMOVE, "svc-1", "web", null, 0L, NOW);
        assertEquals(1, gateway.calls, "the engine accepted the change even though the chain lost the row");
        assertEquals(1, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    private static UnitOfWork broken() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
    }

    /** Reads one whitelisted key out of an audit detail without depending on the order of the others. */
    private static String valueOf(String detail, String key) {
        for (String part : detail.split(" ")) {
            if (part.startsWith(key + "=")) {
                return part.substring(key.length() + 1);
            }
        }
        return null;
    }

    private static final class Agents implements AgentStore {
        private final AgentRecord agent = new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, null);

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return tenant.equals(TENANT) && id.equals(AGENT) ? Optional.of(agent) : Optional.empty();
        }

        @Override
        public void save(AgentRecord ignored) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    private static final class RecordingGateway implements DockerSwarmGateway {
        int calls;
        SwarmServiceAction action;
        String serviceId;
        String confirmName;
        String image;
        long version;

        @Override
        public DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public DockerListing<SwarmServicesResult.Service> services(AgentRecord agent) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void changeService(
                AgentRecord agent,
                SwarmServiceAction action,
                String serviceId,
                String confirmName,
                String image,
                long version) {
            calls++;
            this.action = action;
            this.serviceId = serviceId;
            this.confirmName = confirmName;
            this.image = image;
            this.version = version;
        }

        @Override
        public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
            throw new AssertionError("the change test never upserts a whole service");
        }

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent,
                SwarmLogTarget target,
                String targetId,
                int tail,
                boolean follow,
                DockerLogListener listener) {
            throw new AssertionError("the service test never streams logs");
        }

        @Override
        public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
            throw new AssertionError("the service test never changes the cluster");
        }
    }
}
