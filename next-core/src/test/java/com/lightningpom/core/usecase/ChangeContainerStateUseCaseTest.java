package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The container actions: one verb per transition, audited after the engine accepted, and no row for a refusal.
 *
 * <p>The audit row is the product here. A platform that pauses a container and writes nothing leaves the
 * operator who asks "who did that" with a container that is quiet and no answer.
 */
class ChangeContainerStateUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000d1"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000d2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));

    /**
     * Written out rather than read from {@code verb()}: asserting against the function under test would pass
     * while START and STOP were swapped, which is exactly the mistake this table exists to catch.
     */
    private static final Map<DockerContainerAction, String> EXPECTED_VERBS = Map.of(
            DockerContainerAction.START, "docker.container.start",
            DockerContainerAction.STOP, "docker.container.stop",
            DockerContainerAction.RESTART, "docker.container.restart",
            DockerContainerAction.PAUSE, "docker.container.pause",
            DockerContainerAction.UNPAUSE, "docker.container.unpause",
            DockerContainerAction.REMOVE, "docker.container.remove");

    @Test
    void everyActionWritesItsOwnVerbAndOnlyTheContainerItTouched() {
        for (DockerContainerAction action : DockerContainerAction.values()) {
            RecordingAudit audit = new RecordingAudit();
            FakeDocker docker = new FakeDocker();
            ChangeContainerStateUseCase useCase =
                    new ChangeContainerStateUseCase(new Agents(), docker, audit, NoTransactionUnitOfWork.INSTANCE);

            boolean force = action == DockerContainerAction.REMOVE;
            useCase.change(OWNER, TENANT, AGENT, action, "web-1", force, NOW);

            assertEquals(List.of("web-1"), docker.acted, "the engine got the container the caller named");
            assertEquals(1, audit.events.size(), "one action is one event: " + action);
            AuditEvent event = audit.events.getFirst();
            assertEquals(EXPECTED_VERBS.get(action), event.action(), "one verb per transition");
            assertEquals("agent/" + AGENT, event.target(), "the event names the machine, as command events do");
            assertTrue(event.detail().contains("container=web-1"), "the detail names the container: " + event.detail());
            assertEquals(force, event.detail().contains("force=true"), "force is recorded only when it was used");
        }
    }

    @Test
    void aRefusedEngineLeavesTheChainEmpty() {
        RecordingAudit audit = new RecordingAudit();
        FakeDocker docker = new FakeDocker();
        docker.refuse = new DockerRejectedException(DockerRejectedException.Reason.FAILED, "the engine said no");
        ChangeContainerStateUseCase useCase =
                new ChangeContainerStateUseCase(new Agents(), docker, audit, NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                DockerRejectedException.class,
                () -> useCase.change(OWNER, TENANT, AGENT, DockerContainerAction.STOP, "web-1", false, NOW));

        assertTrue(audit.events.isEmpty(), "nothing changed on the machine, so nothing belongs on the chain");
    }

    /**
     * The dispatch gap on the container verbs: the engine accepted the transition before the append ran, so
     * a rolled-back bookkeeping cannot recall it. The use case returns normally and the loss is one tick of
     * the gap counter - the only evidence the chain check cannot see.
     */
    @Test
    void aRolledBackAppendAfterAnAcceptedActionReturnsAndTicksTheGapCounter() {
        RecordingAudit audit = new RecordingAudit();
        FakeDocker docker = new FakeDocker();
        AuditGapCounter gaps = new AuditGapCounter();
        ChangeContainerStateUseCase useCase =
                new ChangeContainerStateUseCase(new Agents(), docker, audit, broken(), gaps);

        useCase.change(OWNER, TENANT, AGENT, DockerContainerAction.STOP, "web-1", false, NOW);

        assertEquals(List.of("web-1"), docker.acted, "the engine accepted the stop before the append ran");
        assertTrue(audit.events.isEmpty(), "the transaction rolled the chain row back");
        assertEquals(1L, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    private static UnitOfWork broken() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
    }

    @Test
    void forceIsMeaninglessOnAnythingButRemove() {
        RecordingAudit audit = new RecordingAudit();
        FakeDocker docker = new FakeDocker();
        ChangeContainerStateUseCase useCase =
                new ChangeContainerStateUseCase(new Agents(), docker, audit, NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.change(OWNER, TENANT, AGENT, DockerContainerAction.START, "web-1", true, NOW));

        assertTrue(docker.acted.isEmpty(), "the request never reached the engine");
        assertTrue(audit.events.isEmpty(), "and nothing was recorded");
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheEngine() {
        RecordingAudit audit = new RecordingAudit();
        FakeDocker docker = new FakeDocker();
        ChangeContainerStateUseCase useCase =
                new ChangeContainerStateUseCase(new Agents(), docker, audit, NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                RuntimeException.class,
                () -> useCase.change(
                        OWNER,
                        TENANT,
                        new AgentId(UUID.randomUUID()),
                        DockerContainerAction.START,
                        "web-1",
                        false,
                        NOW));

        assertTrue(docker.acted.isEmpty(), "no engine was asked about a machine this tenant does not have");
    }

    private static final class FakeDocker implements DockerGateway {

        private final List<String> acted = new ArrayList<>();
        private RuntimeException refuse;

        @Override
        public DockerListing<DockerContainersResult.Container> containers(AgentRecord agent) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public DockerListing<DockerImagesResult.Image> images(AgentRecord agent) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public DockerListing<DockerNetworksResult.Network> networks(AgentRecord agent) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public DockerListing<DockerVolumesResult.Volume> volumes(AgentRecord agent) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void act(AgentRecord agent, DockerContainerAction action, String containerId, boolean force) {
            if (refuse != null) {
                throw refuse;
            }
            acted.add(containerId);
        }

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public DockerExec openExec(
                AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void pull(
                AgentRecord agent,
                String image,
                String registryHost,
                DockerRegistryCredentials credentials,
                Consumer<DockerPullProgress> progress) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void removeImage(AgentRecord agent, String image, boolean force) {
            throw new UnsupportedOperationException("not this test");
        }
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
            return List.of();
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
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            throw new UnsupportedOperationException();
        }
    }
}
