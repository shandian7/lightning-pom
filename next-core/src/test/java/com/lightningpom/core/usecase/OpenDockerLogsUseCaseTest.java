package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Opening a log stream: who may, which bounds are refused before the machine is resolved, and what the gateway sees.
 *
 * <p>The use case adds nothing to the wire; its whole product is the order of the refusals and the handle it hands
 * back. A request that reached the gateway with an operator's bad tail would become a timeout on the machine
 * instead of a 400 at the boundary, which is the failure these assertions exist to keep impossible.
 */
class OpenDockerLogsUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000d1"));
    private static final TenantId OTHER_TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000d3"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000d2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final Principal OWNER = principal(TENANT, Role.OWNER);
    private static final Principal OBSERVER = principal(TENANT, Role.OBSERVER);
    private static final DockerLogListener IGNORED = new DockerLogListener() {
        @Override
        public void chunk(String text) {}

        @Override
        public void closed(DockerLogCloseReason reason) {}

        @Override
        public void failed(String reason) {}
    };

    @Test
    void anObserverMayNotReadContainerLogs() {
        FakeDocker docker = new FakeDocker();
        Agents agents = new Agents(active());
        OpenDockerLogsUseCase useCase = new OpenDockerLogsUseCase(agents, docker);

        assertThrows(
                AuthorizationException.class,
                () -> useCase.open(OBSERVER, TENANT, AGENT, "web-1", 100, false, IGNORED));

        assertFalse(agents.lookedUp, "authorization comes before the machine lookup");
        assertFalse(docker.opened, "an observer's request never reaches an agent");
    }

    @Test
    void aCallerFromAnotherTenantIsRefused() {
        FakeDocker docker = new FakeDocker();
        Agents agents = new Agents(active());
        OpenDockerLogsUseCase useCase = new OpenDockerLogsUseCase(agents, docker);
        Principal outsider = principal(OTHER_TENANT, Role.OWNER);

        assertThrows(
                AuthorizationException.class,
                () -> useCase.open(outsider, TENANT, AGENT, "web-1", 100, false, IGNORED));

        assertFalse(agents.lookedUp);
        assertFalse(docker.opened);
    }

    @Test
    void anUnknownAgentIsRefusedBeforeTheGateway() {
        FakeDocker docker = new FakeDocker();
        OpenDockerLogsUseCase useCase = new OpenDockerLogsUseCase(new Agents(active()), docker);

        assertThrows(
                AgentUnreachableException.class,
                () -> useCase.open(OWNER, TENANT, new AgentId(UUID.randomUUID()), "web-1", 100, false, IGNORED));
        assertFalse(docker.opened);
    }

    @Test
    void aRevokedAgentIsRefusedBeforeTheGateway() {
        FakeDocker docker = new FakeDocker();
        OpenDockerLogsUseCase useCase = new OpenDockerLogsUseCase(new Agents(revoked()), docker);

        AgentUnreachableException refused = assertThrows(
                AgentUnreachableException.class,
                () -> useCase.open(OWNER, TENANT, AGENT, "web-1", 100, false, IGNORED));

        assertTrue(refused.getMessage().contains("revoked"), refused.getMessage());
        assertFalse(docker.opened);
    }

    @Test
    void aMalformedContainerIdIsRefusedBeforeTheLookup() {
        for (String containerId : Arrays.asList(null, "", " ", "web/1", "-web", "web 1")) {
            Agents agents = new Agents(active());
            FakeDocker docker = new FakeDocker();
            OpenDockerLogsUseCase useCase = new OpenDockerLogsUseCase(agents, docker);

            assertThrows(
                    IllegalArgumentException.class,
                    () -> useCase.open(OWNER, TENANT, AGENT, containerId, 100, false, IGNORED),
                    "container id " + containerId);
            assertFalse(agents.lookedUp, "a bad id is the request's own shape: it must not ask the roster");
            assertFalse(docker.opened);
        }
    }

    @Test
    void aTailOutsideTheWireBoundsIsRefusedBeforeTheLookup() {
        for (int tail : List.of(0, -1, 1_001, Integer.MAX_VALUE)) {
            Agents agents = new Agents(active());
            FakeDocker docker = new FakeDocker();
            OpenDockerLogsUseCase useCase = new OpenDockerLogsUseCase(agents, docker);

            assertThrows(
                    IllegalArgumentException.class,
                    () -> useCase.open(OWNER, TENANT, AGENT, "web-1", tail, false, IGNORED),
                    "tail " + tail);
            assertFalse(agents.lookedUp);
            assertFalse(docker.opened);
        }
    }

    @Test
    void theTailBoundsAreInclusive() {
        for (int tail : List.of(1, 1_000)) {
            FakeDocker docker = new FakeDocker();
            OpenDockerLogsUseCase useCase = new OpenDockerLogsUseCase(new Agents(active()), docker);

            useCase.open(OWNER, TENANT, AGENT, "web-1", tail, false, IGNORED);

            assertTrue(docker.opened, "tail " + tail + " is inside the wire's own inclusive bounds");
            assertEquals(tail, docker.tail);
        }
    }

    @Test
    void aValidOpenPassesTheResolvedAgentAndTheListenerThroughAndReturnsTheHandle() {
        Agents agents = new Agents(active());
        FakeDocker docker = new FakeDocker();
        OpenDockerLogsUseCase useCase = new OpenDockerLogsUseCase(agents, docker);

        DockerLogStream handle = useCase.open(OWNER, TENANT, AGENT, "web-1", 42, true, IGNORED);

        assertSame(docker.stream, handle, "the caller closes the handle the gateway opened");
        assertEquals(AGENT, docker.agent.id());
        assertEquals("web-1", docker.containerId);
        assertEquals(42, docker.tail);
        assertTrue(docker.follow);
        assertSame(IGNORED, docker.listener, "the listener the caller passed is the one the gateway receives");
        assertTrue(agents.lookedUp);

        handle.close();
        assertTrue(docker.stream.closed, "the returned handle is the caller's way to stop the stream");
    }

    private static Principal principal(TenantId tenant, Role role) {
        return new Principal(UUID.randomUUID().toString(), tenant, Set.of(role));
    }

    private static AgentRecord active() {
        return new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, null);
    }

    private static AgentRecord revoked() {
        return new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, NOW);
    }

    private static final class FakeDocker implements DockerGateway {

        private AgentRecord agent;
        private String containerId;
        private int tail;
        private boolean follow;
        private DockerLogListener listener;
        private boolean opened;
        private final FakeStream stream = new FakeStream();

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
            this.opened = true;
            this.agent = agent;
            this.containerId = containerId;
            this.tail = tail;
            this.follow = follow;
            this.listener = listener;
            return stream;
        }

        @Override
        public DockerExec openExec(
                AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
            throw new UnsupportedOperationException("not this test");
        }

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

    private static final class FakeStream extends DockerLogStream {

        private boolean closed;

        @Override
        public void close() {
            closed = true;
        }
    }

    private static final class Agents implements AgentStore {

        private final AgentRecord record;
        private boolean lookedUp;

        private Agents(AgentRecord record) {
            this.record = record;
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            lookedUp = true;
            return tenant.equals(TENANT) && id.equals(AGENT) ? Optional.of(record) : Optional.empty();
        }

        @Override
        public void save(AgentRecord ignored) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            throw new UnsupportedOperationException("not this test");
        }
    }
}
