package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * Whole-service creates and rewrites: a distinct verb for each, the engine's id returned, and no customer
 * content in the chain.
 *
 * <p>The spec is where an operator's environment values and command live. A chain that recorded the spec
 * would leak those into an append-only record nobody can redact, so this test pins that the detail holds only
 * the service id and name - and that create and update do not collapse into one generic verb.
 */
class UpsertSwarmServiceUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f1"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000f2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_200_000L);
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Principal OPERATOR =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

    private static SwarmServiceSpec spec() {
        return new SwarmServiceSpec(
                "web",
                SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                3,
                "nginx:1.27",
                null,
                null,
                null,
                List.of("SECRET_VALUE=do-not-log"),
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    void aCreateWritesCreateAndReturnsTheEngineId() {
        RecordingAudit audit = new RecordingAudit();
        RecordingGateway gateway = new RecordingGateway();
        UpsertSwarmServiceUseCase useCase =
                new UpsertSwarmServiceUseCase(new Agents(), gateway, audit, NoTransactionUnitOfWork.INSTANCE);

        String id = useCase.upsert(OWNER, TENANT, AGENT, spec(), null, 0L, NOW);

        assertEquals("svc-new", id, "the id the engine assigned is the one handed back");
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("docker.swarm.service.create", event.action());
        assertEquals("agent/" + AGENT, event.target());
        assertTrue(event.detail().contains("service=svc-new"));
        assertTrue(event.detail().contains("name=web"));
        assertFalse(event.detail().contains("SECRET_VALUE"), "env values never enter the chain");
        assertEquals(true, gateway.create);
        assertEquals(null, gateway.serviceId);
    }

    @Test
    void anUpdateWritesUpdateAndCarriesTheVersion() {
        RecordingAudit audit = new RecordingAudit();
        RecordingGateway gateway = new RecordingGateway();
        UpsertSwarmServiceUseCase useCase =
                new UpsertSwarmServiceUseCase(new Agents(), gateway, audit, NoTransactionUnitOfWork.INSTANCE);

        String id = useCase.upsert(OPERATOR, TENANT, AGENT, spec(), "svc-1", 7L, NOW);

        assertEquals("svc-1", id);
        assertEquals("docker.swarm.service.update", audit.events.getFirst().action());
        assertEquals(false, gateway.create);
        assertEquals(7L, gateway.version);
        assertEquals("svc-1", gateway.serviceId);
    }

    @Test
    void anObserverCannotUpsertAndNothingReachesTheEngine() {
        RecordingGateway gateway = new RecordingGateway();
        UpsertSwarmServiceUseCase useCase = new UpsertSwarmServiceUseCase(
                new Agents(), gateway, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        assertThrows(
                AuthorizationException.class, () -> useCase.upsert(OBSERVER, TENANT, AGENT, spec(), null, 0L, NOW));
        assertEquals(0, gateway.calls, "no frame was sent for a caller who may not manage the cluster's services");
    }

    @Test
    void theActionIsTheTwoLevelServiceOne() {
        assertEquals(Action.MANAGE_DOCKER_SWARM_SERVICE, UpsertSwarmServiceUseCase.ACTION);
        assertEquals("docker.swarm.service.create", UpsertSwarmServiceUseCase.verb(true));
        assertEquals("docker.swarm.service.update", UpsertSwarmServiceUseCase.verb(false));
    }

    @Test
    void aFailedAppendCountsAGapButKeepsTheChange() {
        AuditGapCounter gaps = new AuditGapCounter();
        RecordingGateway gateway = new RecordingGateway();
        UpsertSwarmServiceUseCase useCase =
                new UpsertSwarmServiceUseCase(new Agents(), gateway, new RecordingAudit(), broken(), gaps);
        String id = useCase.upsert(OWNER, TENANT, AGENT, spec(), "svc-1", 7L, NOW);
        assertEquals("svc-1", id, "the engine accepted the change even though the chain lost the row");
        assertEquals(1, gaps.count(), "the loss is counted rather than swallowed");
    }

    private static UnitOfWork broken() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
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
        boolean create;
        String serviceId;
        SwarmServiceSpec spec;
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
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
            calls++;
            this.create = serviceId == null;
            this.serviceId = serviceId;
            this.spec = spec;
            this.version = version;
            return serviceId == null ? "svc-new" : serviceId;
        }

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent,
                SwarmLogTarget target,
                String targetId,
                int tail,
                boolean follow,
                DockerLogListener listener) {
            throw new AssertionError("the upsert test never streams logs");
        }

        @Override
        public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
            throw new AssertionError("the upsert test never changes the cluster");
        }
    }
}
