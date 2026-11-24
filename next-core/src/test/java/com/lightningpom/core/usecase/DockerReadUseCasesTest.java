package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.AgentNotDispatchableException;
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
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * The four read-only Docker surfaces: one machine's containers, images, networks and volumes.
 *
 * <p>The listing is the gateway's answer untouched, including the truncation flag - the operator has to be
 * able to tell "the engine runs five" from "the frame could only carry five". The scope is the machine
 * lookup every other Docker entry point shares, so an unknown id, a revoked row and a runner row each answer
 * their own refusal before the gateway is asked.
 */
class DockerReadUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f2"));
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final AgentId AGENT = AgentId.random();

    private final Agents agents = new Agents(agent(SubjectKind.AGENT, null));
    private final Gateway gateway = new Gateway();

    @Test
    void theFourListsReturnWhatTheEngineAnsweredAndSayWhetherItWasCut() {
        assertEquals(
                "web",
                new ListDockerContainersUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertEquals(
                "nginx:1.27",
                new ListDockerImagesUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .repoTags()
                        .getFirst());
        assertEquals(
                "bridge",
                new ListDockerNetworksUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertEquals(
                "app-data",
                new ListDockerVolumesUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertTrue(new ListDockerVolumesUseCase(agents, gateway)
                .list(OPERATOR, TENANT, AGENT)
                .truncated());
        assertEquals(5, gateway.calls, "the volumes read ran twice: once for the row, once for the flag");
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheGatewayIsAsked() {
        assertThrows(
                AgentUnreachableException.class,
                () -> new ListDockerContainersUseCase(agents, gateway).list(OPERATOR, TENANT, AgentId.random()));
        assertEquals(0, gateway.calls);
    }

    @Test
    void aRevokedMachineAndARunnerRowAreRefused() {
        agents.row = agent(SubjectKind.AGENT, NOW);
        assertThrows(
                AgentUnreachableException.class,
                () -> new ListDockerImagesUseCase(agents, gateway).list(OPERATOR, TENANT, AGENT));

        agents.row = agent(SubjectKind.RUNNER, null);
        assertThrows(
                AgentNotDispatchableException.class,
                () -> new ListDockerNetworksUseCase(agents, gateway).list(OPERATOR, TENANT, AGENT));
    }

    @Test
    void theObserverCannotReadWhatIsRunningOnACustomerMachine() {
        assertThrows(
                AuthorizationException.class,
                () -> new ListDockerVolumesUseCase(agents, gateway).list(OBSERVER, TENANT, AGENT));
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

    private static final class Gateway implements DockerGateway {

        private int calls;

        @Override
        public DockerListing<DockerContainersResult.Container> containers(AgentRecord agent) {
            calls++;
            return DockerListing.complete(List.of(
                    new DockerContainersResult.Container("c1", "web", "nginx:1.27", "running", "Up 2 minutes")));
        }

        @Override
        public DockerListing<DockerImagesResult.Image> images(AgentRecord agent) {
            calls++;
            return DockerListing.complete(
                    List.of(new DockerImagesResult.Image("i1", List.of("nginx:1.27"), 187_000_000L, 1_700_000_000L)));
        }

        @Override
        public DockerListing<DockerNetworksResult.Network> networks(AgentRecord agent) {
            calls++;
            return DockerListing.complete(List.of(new DockerNetworksResult.Network("n1", "bridge", "bridge", "local")));
        }

        @Override
        public DockerListing<DockerVolumesResult.Volume> volumes(AgentRecord agent) {
            calls++;
            return new DockerListing<>(
                    List.of(new DockerVolumesResult.Volume("app-data", "local", "/var/lib/docker/volumes/app-data")),
                    true);
        }

        @Override
        public void act(AgentRecord agent, DockerContainerAction action, String containerId, boolean force) {
            throw new UnsupportedOperationException("read-only test");
        }

        @Override
        public void removeImage(AgentRecord agent, String image, boolean force) {
            throw new UnsupportedOperationException("read-only test");
        }

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
            throw new UnsupportedOperationException("read-only test");
        }

        @Override
        public DockerExec openExec(
                AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
            throw new UnsupportedOperationException("read-only test");
        }

        @Override
        public void pull(
                AgentRecord agent,
                String image,
                String registryHost,
                DockerRegistryCredentials credentials,
                Consumer<DockerPullProgress> progress) {
            throw new UnsupportedOperationException("read-only test");
        }
    }
}
