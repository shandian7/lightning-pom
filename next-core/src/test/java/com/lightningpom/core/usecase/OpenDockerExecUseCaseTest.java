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
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * Opening an interactive exec: who may, which bounds are refused before the machine is resolved, and what the
 * chain records once one is open.
 *
 * <p>The use case adds nothing to the wire; its whole product is the order of the refusals, the handle it hands
 * back, and exactly one {@code docker.exec} row per opened session. A request that reached the gateway with an
 * operator's bad argv would become a timeout on the machine instead of a refusal at the boundary, and a detail
 * that quoted stdin or output would put a shell's contents on an append-only chain.
 */
class OpenDockerExecUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e1"));
    private static final TenantId OTHER_TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e3"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000e2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final Principal OWNER = principal(TENANT, Role.OWNER);
    private static final Principal OBSERVER = principal(TENANT, Role.OBSERVER);
    private static final DockerExecListener IGNORED = new DockerExecListener() {
        @Override
        public void output(DockerExecStream stream, String text) {}

        @Override
        public void exit(int exitCode) {}

        @Override
        public void failed(String reason) {}
    };

    @Test
    void anObserverMayNotOpenAnExecSession() {
        FakeDocker docker = new FakeDocker();
        Agents agents = new Agents(active());
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(agents, docker, audit);

        assertThrows(
                AuthorizationException.class,
                () -> useCase.open(OBSERVER, TENANT, AGENT, "web-1", List.of("sh"), null, IGNORED, NOW));

        assertFalse(agents.lookedUp, "authorization comes before the machine lookup");
        assertFalse(docker.attempted, "an observer's request never reaches an agent");
        assertTrue(audit.events.isEmpty(), "a refused request leaves no event");
    }

    @Test
    void aCallerFromAnotherTenantIsRefused() {
        FakeDocker docker = new FakeDocker();
        Agents agents = new Agents(active());
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(agents, docker, audit);
        Principal outsider = principal(OTHER_TENANT, Role.OWNER);

        assertThrows(
                AuthorizationException.class,
                () -> useCase.open(outsider, TENANT, AGENT, "web-1", List.of("sh"), null, IGNORED, NOW));

        assertFalse(agents.lookedUp);
        assertFalse(docker.attempted);
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void anUnknownAgentIsRefusedBeforeTheGateway() {
        FakeDocker docker = new FakeDocker();
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(new Agents(active()), docker, audit);

        assertThrows(
                AgentUnreachableException.class,
                () -> useCase.open(
                        OWNER, TENANT, new AgentId(UUID.randomUUID()), "web-1", List.of("sh"), null, IGNORED, NOW));
        assertFalse(docker.attempted);
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aRevokedAgentIsRefusedBeforeTheGateway() {
        FakeDocker docker = new FakeDocker();
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(new Agents(revoked()), docker, audit);

        AgentUnreachableException refused = assertThrows(
                AgentUnreachableException.class,
                () -> useCase.open(OWNER, TENANT, AGENT, "web-1", List.of("sh"), null, IGNORED, NOW));

        assertTrue(refused.getMessage().contains("revoked"), refused.getMessage());
        assertFalse(docker.attempted);
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aMalformedContainerIdIsRefusedBeforeTheLookup() {
        for (String containerId : Arrays.asList(null, "", " ", "web/1", "-web", "web 1")) {
            Agents agents = new Agents(active());
            FakeDocker docker = new FakeDocker();
            RecordingAudit audit = new RecordingAudit();

            assertThrows(
                    IllegalArgumentException.class,
                    () -> useCase(agents, docker, audit)
                            .open(OWNER, TENANT, AGENT, containerId, List.of("sh"), null, IGNORED, NOW),
                    "container id " + containerId);
            assertFalse(agents.lookedUp, "a bad id is the request's own shape: it must not ask the roster");
            assertFalse(docker.attempted);
            assertTrue(audit.events.isEmpty());
        }
    }

    @Test
    void aMissingOrEmptyArgvIsRefusedBeforeTheLookup() {
        assertThrows(
                NullPointerException.class,
                () -> useCase(new Agents(active()), new FakeDocker(), new RecordingAudit())
                        .open(OWNER, TENANT, AGENT, "web-1", null, null, IGNORED, NOW),
                "argv is not optional: an empty terminal would open a process that does nothing");
        for (List<String> command : List.of(List.<String>of(), List.of(""), Arrays.asList("sh", null))) {
            Agents agents = new Agents(active());
            FakeDocker docker = new FakeDocker();
            RecordingAudit audit = new RecordingAudit();
            assertThrows(
                    RuntimeException.class,
                    () -> useCase(agents, docker, audit)
                            .open(OWNER, TENANT, AGENT, "web-1", command, null, IGNORED, NOW),
                    "argv " + command);
            assertFalse(agents.lookedUp);
            assertFalse(docker.attempted);
            assertTrue(audit.events.isEmpty());
        }
    }

    @Test
    void theArgvBoundariesAreTheWireRecords() {
        List<List<String>> tooMany = new ArrayList<>();
        List<String> sixtyFive = new ArrayList<>();
        for (int index = 0; index < 65; index++) {
            sixtyFive.add("a");
        }
        tooMany.add(sixtyFive);
        tooMany.add(List.of("a".repeat(4_097)));
        tooMany.add(List.of("a".repeat(4_000), "a".repeat(4_000), "a".repeat(4_000), "a".repeat(4_000), "a"));

        for (List<String> command : tooMany) {
            Agents agents = new Agents(active());
            FakeDocker docker = new FakeDocker();
            RecordingAudit audit = new RecordingAudit();
            assertThrows(
                    IllegalArgumentException.class,
                    () -> useCase(agents, docker, audit)
                            .open(OWNER, TENANT, AGENT, "web-1", command, null, IGNORED, NOW),
                    "argv with " + command.size() + " element(s)");
            assertFalse(agents.lookedUp, "the argv bound is checked before the machine is asked");
            assertFalse(docker.attempted);
            assertTrue(audit.events.isEmpty());
        }
    }

    @Test
    void theArgvBoundariesAreInclusive() {
        List<String> command = List.of("a".repeat(4_000), "a".repeat(4_000), "a".repeat(4_000), "a".repeat(4_000));
        FakeDocker docker = new FakeDocker();
        OpenDockerExecUseCase useCase = useCase(new Agents(active()), docker, new RecordingAudit());

        useCase.open(OWNER, TENANT, AGENT, "web-1", command, null, IGNORED, NOW);

        assertTrue(docker.attempted, "exactly 16,000 characters is inside the wire's inclusive bound");
        assertEquals(command, docker.command);
    }

    @Test
    void aUserThatIsTooLongOrCarriesAControlCharacterIsRefusedBeforeTheLookup() {
        for (String user : List.of("a".repeat(257), "root\n", "root\u0000")) {
            Agents agents = new Agents(active());
            FakeDocker docker = new FakeDocker();
            RecordingAudit audit = new RecordingAudit();
            assertThrows(
                    IllegalArgumentException.class,
                    () -> useCase(agents, docker, audit)
                            .open(OWNER, TENANT, AGENT, "web-1", List.of("sh"), user, IGNORED, NOW),
                    "user " + user);
            assertFalse(agents.lookedUp);
            assertFalse(docker.attempted);
            assertTrue(audit.events.isEmpty());
        }
    }

    @Test
    void aBlankUserMeansTheContainersOwnUserAndIsAccepted() {
        FakeDocker docker = new FakeDocker();
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(new Agents(active()), docker, audit);

        useCase.open(OWNER, TENANT, AGENT, "web-1", List.of("sh"), "   ", IGNORED, NOW);

        assertTrue(docker.attempted);
        assertTrue(audit.events.getFirst().detail().contains("username=<container-default>"));
    }

    @Test
    void aNullListenerIsRefusedAfterAuthorizationAndBeforeTheMachineCompoundsTheRequest() {
        Agents agents = new Agents(active());
        FakeDocker docker = new FakeDocker();
        RecordingAudit audit = new RecordingAudit();

        assertThrows(
                NullPointerException.class,
                () -> useCase(agents, docker, audit)
                        .open(OWNER, TENANT, AGENT, "web-1", List.of("sh"), null, null, NOW));
        assertFalse(agents.lookedUp);
        assertFalse(docker.attempted);
    }

    @Test
    void aValidOpenPassesTheRequestThroughAndReturnsTheCallersHandle() {
        Agents agents = new Agents(active());
        FakeDocker docker = new FakeDocker();
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(agents, docker, audit);

        DockerExec handle =
                useCase.open(OWNER, TENANT, AGENT, "web-1", List.of("sh", "-c", "echo hi"), "root", IGNORED, NOW);

        assertSame(docker.exec, handle, "the caller closes the handle the gateway opened");
        assertEquals(AGENT, docker.agent.id());
        assertEquals("web-1", docker.containerId);
        assertEquals(List.of("sh", "-c", "echo hi"), docker.command);
        assertEquals("root", docker.user);
        assertSame(IGNORED, docker.listener, "the listener the caller passed is the one the gateway receives");
        assertTrue(agents.lookedUp);

        handle.close();
        assertTrue(docker.exec.closed, "the returned handle is the caller's way to stop the process");
    }

    @Test
    void oneOpenedSessionWritesExactlyOneAuditRowNamingTheContainerUserAndArgv() {
        FakeDocker docker = new FakeDocker();
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(new Agents(active()), docker, audit);

        useCase.open(OWNER, TENANT, AGENT, "web-1", List.of("sh", "-c", "echo hi"), "root", IGNORED, NOW);

        assertEquals(1, audit.events.size(), "one row per session, not one per frame");
        AuditEvent event = audit.events.getFirst();
        assertEquals(TENANT, event.tenant());
        assertEquals(OWNER.id(), event.actor());
        assertEquals("docker.exec", event.action());
        assertEquals("agent/" + AGENT, event.target());
        assertEquals(NOW, event.occurredAt());
        String detail = event.detail();
        assertTrue(detail.startsWith("container=web-1 "), detail);
        assertTrue(detail.contains(" username=root "), detail);
        assertTrue(detail.contains(" argv=sh -c echo hi"), detail);
        assertTrue(detail.contains(" truncated=false"), detail);
        assertFalse(detail.contains("stdin="), "stdin is not chain evidence: " + detail);
        assertFalse(detail.contains("stdout"), "output is not chain evidence: " + detail);
        assertFalse(detail.contains("stderr"), "output is not chain evidence: " + detail);
        assertTrue(detail.length() <= AuditEvent.MAX_DETAIL_CHARS, "the detail fits the column: " + detail.length());
    }

    @Test
    void aLongArgvIsSummarizedAndSaysSo() {
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(new Agents(active()), new FakeDocker(), audit);

        useCase.open(OWNER, TENANT, AGENT, "web-1", List.of("x".repeat(3_000)), null, IGNORED, NOW);

        String detail = audit.events.getFirst().detail();
        assertTrue(detail.contains("truncated=true"), detail);
        int start = detail.indexOf("argv=") + "argv=".length();
        int end = detail.indexOf(" truncated=");
        String summary = detail.substring(start, end);
        assertEquals(OpenDockerExecUseCase.MAX_ARGV_CHARS + 3, summary.length(), "512 characters and an ellipsis");
        assertTrue(summary.endsWith("..."), summary);
    }

    @Test
    void aMachineThatCannotOpenTheSessionWritesNoAuditRow() {
        FakeDocker docker = new FakeDocker();
        docker.refuse = new DockerRejectedException(
                DockerRejectedException.Reason.NOT_SUPPORTED, "agent never advertised docker");
        RecordingAudit audit = new RecordingAudit();
        OpenDockerExecUseCase useCase = useCase(new Agents(active()), docker, audit);

        assertThrows(
                DockerRejectedException.class,
                () -> useCase.open(OWNER, TENANT, AGENT, "web-1", List.of("sh"), null, IGNORED, NOW));

        assertTrue(docker.attempted);
        assertTrue(audit.events.isEmpty(), "nothing was opened, so there is no event to record");
    }

    @Test
    void aChainThatCannotRecordTheOpenStopsTheSessionItJustStarted() {
        FakeDocker docker = new FakeDocker();
        RecordingAudit audit = new RecordingAudit();
        audit.fail = true;
        OpenDockerExecUseCase useCase = useCase(new Agents(active()), docker, audit);

        assertThrows(
                IllegalStateException.class,
                () -> useCase.open(OWNER, TENANT, AGENT, "web-1", List.of("sh"), null, IGNORED, NOW));

        assertTrue(docker.exec.closed, "an unaudited terminal must not be left running");
    }

    private static OpenDockerExecUseCase useCase(AgentStore agents, DockerGateway docker, AuditRecorder audit) {
        UnitOfWork direct = new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                return work.get();
            }
        };
        return new OpenDockerExecUseCase(agents, docker, audit, direct);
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

    private static final class RecordingAudit implements AuditRecorder {

        private final List<AuditEvent> events = new ArrayList<>();
        private boolean fail;

        @Override
        public void append(AuditEvent event) {
            if (fail) {
                throw new IllegalStateException("the chain is unavailable");
            }
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            throw new UnsupportedOperationException("not this test");
        }
    }

    private static final class FakeDocker implements DockerGateway {

        private boolean attempted;
        private AgentRecord agent;
        private String containerId;
        private List<String> command;
        private String user;
        private DockerExecListener listener;
        private RuntimeException refuse;
        private final FakeExec exec = new FakeExec();

        @Override
        public DockerExec openExec(
                AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
            this.attempted = true;
            if (refuse != null) {
                throw refuse;
            }
            this.agent = agent;
            this.containerId = containerId;
            this.command = command;
            this.user = user;
            this.listener = listener;
            return exec;
        }

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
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

    private static final class FakeExec extends DockerExec {

        private boolean closed;

        @Override
        public void input(String text) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void closeInput() {
            throw new UnsupportedOperationException("not this test");
        }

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
