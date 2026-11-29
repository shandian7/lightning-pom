package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.observation.AuditGapCounter;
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
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The image verbs: a pull is audited on both outcomes, a removal on the engine's acceptance, and the
 * registry credential is opened only for the registry the image itself names.
 */
class PullImageAndRemoveUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f1"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000f2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

    @Test
    void aSuccessfulPullIsAuditedWithItsImageOutcomeAndDuration() {
        DockerRegistryUseCasesTest.RecordingAudit audit = new DockerRegistryUseCasesTest.RecordingAudit();
        FakeDocker docker = new FakeDocker();
        PullImageUseCase useCase = useCase(docker, new Registries(), audit);

        PullImageUseCase.PreparedPull prepared = useCase.prepare(OWNER, TENANT, AGENT, "nginx:1.27", null);
        List<DockerPullProgress> seen = new ArrayList<>();
        useCase.pull(OWNER, prepared, seen::add, NOW);

        assertEquals(List.of("nginx:1.27"), docker.pulled);
        assertEquals(2, seen.size(), "every tick the engine emitted reached the caller's sink");
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("docker.image.pull", event.action());
        assertEquals("agent/" + AGENT, event.target());
        assertTrue(event.detail().startsWith("image=nginx:1.27 result=ok millis="), event.detail());
    }

    @Test
    void aFailedPullIsAuditedTooAndKeepsThePlatformsReasonClass() {
        DockerRegistryUseCasesTest.RecordingAudit audit = new DockerRegistryUseCasesTest.RecordingAudit();
        FakeDocker docker = new FakeDocker();
        docker.refuse = new DockerRejectedException(DockerRejectedException.Reason.TIMED_OUT, "no answer");
        PullImageUseCase useCase = useCase(docker, new Registries(), audit);

        PullImageUseCase.PreparedPull prepared = useCase.prepare(OWNER, TENANT, AGENT, "nginx:1.27", null);

        assertThrows(DockerRejectedException.class, () -> useCase.pull(OWNER, prepared, tick -> {}, NOW));
        assertEquals(1, audit.events.size(), "a pull that failed after ten minutes is what the chain is for");
        assertTrue(
                audit.events.getFirst().detail().contains("result=failed reason=TIMED_OUT"),
                audit.events.getFirst().detail());
    }

    @Test
    void prepareOpensTheRegistryRowForTheNamedHostAndRefusesAnyOther() {
        Registries registries = new Registries();
        registries.create(new DockerRegistry(
                UUID.randomUUID(),
                TENANT,
                "registry.example.com",
                "ops",
                new SealedSecret("sealed:ops:hunter2", 1),
                "owner-1",
                NOW));
        PullImageUseCase useCase =
                useCase(new FakeDocker(), registries, new DockerRegistryUseCasesTest.RecordingAudit());

        PullImageUseCase.PreparedPull prepared =
                useCase.prepare(OWNER, TENANT, AGENT, "registry.example.com/team/app:1", "registry.example.com");
        assertEquals("hunter2", prepared.credentials().secret());
        assertEquals("registry.example.com", prepared.registryHost());

        assertThrows(
                DockerRegistryNotFoundException.class,
                () -> useCase.prepare(OWNER, TENANT, AGENT, "other.example.com/team/app:1", "other.example.com"));
        assertThrows(AuthorizationException.class, () -> useCase.prepare(OBSERVER, TENANT, AGENT, "nginx:1.27", null));
    }

    /**
     * The exfiltration this route used to allow: an OPERATOR names the tenant's private host to open its secret
     * and an attacker's host in the image, and the engine offered the Basic header to the attacker. The pairing
     * check runs before the row is opened, so a mismatch never even decrypts the secret.
     */
    @Test
    void aCredentialIsOnlyOpenedForTheRegistryTheImageNames() {
        Registries registries = new Registries();
        registries.create(new DockerRegistry(
                UUID.randomUUID(),
                TENANT,
                "registry.example.com",
                "ops",
                new SealedSecret("sealed:ops:hunter2", 1),
                "owner-1",
                NOW));
        registries.create(new DockerRegistry(
                UUID.randomUUID(),
                TENANT,
                "docker.io",
                "hub-user",
                new SealedSecret("sealed:hub:hunter3", 1),
                "owner-1",
                NOW));
        PullImageUseCase useCase =
                useCase(new FakeDocker(), registries, new DockerRegistryUseCasesTest.RecordingAudit());

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> useCase.prepare(OWNER, TENANT, AGENT, "attacker.tld/team/app:1", "registry.example.com"));
        assertTrue(refused.getMessage().contains("attacker.tld"), refused.getMessage());
        assertTrue(refused.getMessage().contains("registry.example.com"), refused.getMessage());

        // Docker's own reading: a bare name, a library path and index.docker.io are all Docker Hub. The canonical
        // host is what reaches the agent, so the credential's address and the reference agree.
        for (String image : List.of("nginx:1.27", "library/nginx:1.27", "index.docker.io/library/nginx:1.27")) {
            PullImageUseCase.PreparedPull prepared = useCase.prepare(OWNER, TENANT, AGENT, image, "docker.io");
            assertEquals("docker.io", prepared.registryHost(), image);
            assertEquals("hunter3", prepared.credentials().secret(), image);
        }

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.prepare(OWNER, TENANT, AGENT, "registry.example.com/team/app:1", "docker.io"),
                "a Hub credential must not be attached to a private host");
    }

    @Test
    void aCredentialedPullNamesTheRegistryInTheChainButNeverTheSecret() {
        Registries registries = new Registries();
        registries.create(new DockerRegistry(
                UUID.randomUUID(),
                TENANT,
                "registry.example.com",
                "ops",
                new SealedSecret("sealed:ops:hunter2", 1),
                "owner-1",
                NOW));
        DockerRegistryUseCasesTest.RecordingAudit audit = new DockerRegistryUseCasesTest.RecordingAudit();
        FakeDocker docker = new FakeDocker();
        PullImageUseCase useCase = useCase(docker, registries, audit);

        PullImageUseCase.PreparedPull prepared =
                useCase.prepare(OWNER, TENANT, AGENT, "registry.example.com/team/app:1", "registry.example.com");
        useCase.pull(OWNER, prepared, tick -> {}, NOW);

        assertEquals("hunter2", docker.credentialSecret);
        assertTrue(audit.events.getFirst().detail().contains("registry=registry.example.com"));
        assertTrue(!audit.events.getFirst().detail().contains("hunter2"), "the secret never enters the chain");
    }

    @Test
    void removingAnImageIsAuditedAfterTheEngineAcceptedIt() {
        DockerRegistryUseCasesTest.RecordingAudit audit = new DockerRegistryUseCasesTest.RecordingAudit();
        FakeDocker docker = new FakeDocker();
        RemoveImageUseCase useCase =
                new RemoveImageUseCase(new Agents(), docker, audit, new DockerRegistryUseCasesTest.DirectUnitOfWork());

        useCase.remove(OWNER, TENANT, AGENT, "nginx:1.27", true, NOW);

        assertEquals(List.of("nginx:1.27:true"), docker.removed);
        assertEquals("docker.image.remove", audit.events.getFirst().action());
        assertEquals("image=nginx:1.27 force=true", audit.events.getFirst().detail());
    }

    /** A rolled-back append cannot un-pull the layers: the loss is one tick of the gap counter. */
    @Test
    void aRolledBackAppendAfterAPulledImageTicksTheGapCounter() {
        DockerRegistryUseCasesTest.RecordingAudit audit = new DockerRegistryUseCasesTest.RecordingAudit();
        AuditGapCounter gaps = new AuditGapCounter();
        PullImageUseCase useCase = new PullImageUseCase(
                new Agents(), new Registries(), new FakeCipher(), new FakeDocker(), audit, broken(), gaps);

        PullImageUseCase.PreparedPull prepared = useCase.prepare(OWNER, TENANT, AGENT, "nginx:1.27", null);
        useCase.pull(OWNER, prepared, tick -> {}, NOW);

        assertTrue(audit.events.isEmpty(), "the transaction rolled the chain row back");
        assertEquals(1L, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    /** The same on the remove: the engine deleted the layers either way, so the row's loss is counted. */
    @Test
    void aRolledBackAppendAfterARemovedImageTicksTheGapCounter() {
        DockerRegistryUseCasesTest.RecordingAudit audit = new DockerRegistryUseCasesTest.RecordingAudit();
        FakeDocker docker = new FakeDocker();
        AuditGapCounter gaps = new AuditGapCounter();
        RemoveImageUseCase useCase = new RemoveImageUseCase(new Agents(), docker, audit, broken(), gaps);

        useCase.remove(OWNER, TENANT, AGENT, "nginx:1.27", true, NOW);

        assertEquals(List.of("nginx:1.27:true"), docker.removed, "the engine accepted the removal");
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

    private static PullImageUseCase useCase(
            DockerGateway docker, Registries registries, DockerRegistryUseCasesTest.RecordingAudit audit) {
        return new PullImageUseCase(
                new Agents(),
                registries,
                new FakeCipher(),
                docker,
                audit,
                new DockerRegistryUseCasesTest.DirectUnitOfWork());
    }

    private static final class FakeCipher implements DockerRegistryCipher {

        @Override
        public SealedSecret seal(DockerRegistryCredentials credentials) {
            return new SealedSecret("sealed:" + credentials.username() + ":" + credentials.secret(), 1);
        }

        @Override
        public DockerRegistryCredentials open(SealedSecret sealed) {
            String[] parts = sealed.ciphertext().split(":", 3);
            return new DockerRegistryCredentials(parts[1], parts[2]);
        }
    }

    private static final class Registries implements DockerRegistryStore {

        private final List<DockerRegistry> rows = new ArrayList<>();

        @Override
        public List<DockerRegistry> list(TenantId tenant) {
            return rows;
        }

        @Override
        public Optional<DockerRegistry> find(TenantId tenant, UUID id) {
            return rows.stream().filter(row -> row.id().equals(id)).findFirst();
        }

        @Override
        public Optional<DockerRegistry> findByHost(TenantId tenant, String host) {
            return rows.stream().filter(row -> row.host().equals(host)).findFirst();
        }

        @Override
        public void create(DockerRegistry registry) {
            rows.add(registry);
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.removeIf(row -> row.id().equals(id));
        }
    }

    private static final class FakeDocker implements DockerGateway {

        private final List<String> pulled = new ArrayList<>();
        private final List<String> removed = new ArrayList<>();
        private String credentialSecret;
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
            throw new UnsupportedOperationException("not this test");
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
            pulled.add(image);
            credentialSecret = credentials == null ? null : credentials.secret();
            progress.accept(new DockerPullProgress("request-1", "Pulling from library/nginx", 1, 3));
            progress.accept(new DockerPullProgress("request-1", "Downloading", 2, 3));
            if (refuse != null) {
                throw refuse;
            }
        }

        @Override
        public void removeImage(AgentRecord agent, String image, boolean force) {
            removed.add(image + ":" + force);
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
