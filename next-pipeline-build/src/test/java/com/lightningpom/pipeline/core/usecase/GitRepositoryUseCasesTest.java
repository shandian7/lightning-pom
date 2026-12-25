/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.pipeline.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.build.GitRepositoryTakenException;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.usecase.CreateGitRepositoryUseCase;
import com.lightningpom.core.usecase.ListGitRepositoriesUseCase;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** The repository half: owners record and forget, operators read, and the secrets never leave the cipher. */
class GitRepositoryUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e1"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

    @Test
    void anOwnerRecordsAUrlAndTheChainNamesItWithoutTheSecrets() {
        RecordingAudit audit = new RecordingAudit();
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase useCase =
                new CreateGitRepositoryUseCase(repositories, new FakeCipher(), audit, NoTransactionUnitOfWork.INSTANCE);

        GitRepository created =
                useCase.create(OWNER, TENANT, " https://Git.Example.com/acme/widget.git ", "ops", "hunter2", null, NOW);

        assertEquals(
                "https://git.example.com/acme/widget.git",
                created.url(),
                "the url is normalized before it becomes a key");
        assertEquals("ops", created.username());
        assertEquals("sealed:ops:hunter2:", created.secret().ciphertext());
        assertEquals(1, repositories.rows.size());
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("build.repository.create", event.action());
        assertEquals("repository/https://git.example.com/acme/widget.git", event.target());
        assertEquals("kind=GIT url=https://git.example.com/acme/widget.git username=ops", event.detail());
    }

    @Test
    void anSvnRowUsesItsOwnUrlAndTheSameEnvelope() {
        RecordingAudit audit = new RecordingAudit();
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase useCase =
                new CreateGitRepositoryUseCase(repositories, new FakeCipher(), audit, NoTransactionUnitOfWork.INSTANCE);

        GitRepository created = useCase.create(
                OWNER,
                TENANT,
                "SVN",
                null,
                null,
                "hunter2",
                null,
                "https://SVN.Example.com/acme/trunk",
                "svn-ops",
                "trust-anchor",
                NOW);

        assertEquals(RepositoryKind.SVN, created.kind());
        assertEquals("https://svn.example.com/acme/trunk", created.svnUrl());
        assertEquals("svn-ops", created.svnUsername());
        assertEquals("sealed:svn-ops:hunter2:", created.svnSecret().ciphertext());
        assertEquals("trust-anchor", created.svnTrustAnchor());
        Assertions.assertNull(created.url());
        assertEquals(1, repositories.rows.size());
        assertEquals(
                "kind=SVN url=https://svn.example.com/acme/trunk username=svn-ops",
                audit.events.getFirst().detail());
    }

    @Test
    void aRowCannotMixTheTwoProtocols() {
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase useCase = new CreateGitRepositoryUseCase(
                repositories, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(
                        OWNER,
                        TENANT,
                        "GIT",
                        "https://git.example.com/a",
                        "ops",
                        "p",
                        null,
                        "https://svn.example.com/a",
                        "svn-ops",
                        null,
                        NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(
                        OWNER,
                        TENANT,
                        "SVN",
                        "https://git.example.com/a",
                        "ops",
                        "p",
                        null,
                        "https://svn.example.com/a",
                        "svn-ops",
                        null,
                        NOW));
        assertEquals(0, repositories.rows.size());
    }

    @Test
    void aPrivateKeyRowIsSealedTheSameWay() {
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase useCase = new CreateGitRepositoryUseCase(
                repositories, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        useCase.create(OWNER, TENANT, "git@Git.Example.com:acme/widget.git", "ops", null, "key material", NOW);

        assertEquals(
                "sealed:ops::key material",
                repositories.rows.values().iterator().next().secret().ciphertext());
    }

    @Test
    void neitherNorBothSecretsIsRefusedBeforeAnythingIsWritten() {
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase useCase = new CreateGitRepositoryUseCase(
                repositories, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(OWNER, TENANT, "https://git.example.com/a", "ops", null, null, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(OWNER, TENANT, "https://git.example.com/a", "ops", "p", "k", NOW));
        assertEquals(0, repositories.rows.size(), "a refused create writes no row");
    }

    @Test
    void anOperatorListsButOnlyAnOwnerMayRecordOrForget() {
        Repositories repositories = new Repositories();
        ListGitRepositoriesUseCase list = new ListGitRepositoriesUseCase(repositories);
        CreateGitRepositoryUseCase create = new CreateGitRepositoryUseCase(
                repositories, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        DeleteGitRepositoryUseCase delete = new DeleteGitRepositoryUseCase(
                repositories, new Configs(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        create.create(OWNER, TENANT, "https://git.example.com/acme.git", "ops", "hunter2", null, NOW);
        assertEquals(1, list.list(OPERATOR, TENANT).size());
        assertThrows(AuthorizationException.class, () -> list.list(OBSERVER, TENANT));
        assertThrows(
                AuthorizationException.class,
                () -> create.create(OPERATOR, TENANT, "https://other.example.com/a.git", "ops", "p", null, NOW));
        assertThrows(
                AuthorizationException.class,
                () -> delete.delete(
                        OPERATOR,
                        TENANT,
                        repositories.rows.values().iterator().next().id(),
                        NOW));
    }

    @Test
    void aSecondRowForTheSameUrlIsAClashRefusedByTheStore() {
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase useCase = new CreateGitRepositoryUseCase(
                repositories, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        useCase.create(OWNER, TENANT, "https://git.example.com/acme.git", "ops", "hunter2", null, NOW);

        assertThrows(
                GitRepositoryTakenException.class,
                () -> useCase.create(OWNER, TENANT, "https://git.example.com/acme.git", "ops", "other", null, NOW));
    }

    @Test
    void deleteNamesTheUrlItRemovedAndRefusesAnIdThisTenantDoesNotHave() {
        RecordingAudit audit = new RecordingAudit();
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase create = new CreateGitRepositoryUseCase(
                repositories, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        DeleteGitRepositoryUseCase delete =
                new DeleteGitRepositoryUseCase(repositories, new Configs(), audit, NoTransactionUnitOfWork.INSTANCE);

        GitRepository created =
                create.create(OWNER, TENANT, "https://git.example.com/acme.git", "ops", "hunter2", null, NOW);
        delete.delete(OWNER, TENANT, created.id(), NOW);

        assertEquals(1, audit.events.size());
        assertEquals("build.repository.delete", audit.events.getFirst().action());
        assertEquals(0, repositories.rows.size());
        assertThrows(GitRepositoryNotFoundException.class, () -> delete.delete(OWNER, TENANT, created.id(), NOW));
        assertThrows(GitRepositoryNotFoundException.class, () -> delete.delete(OWNER, TENANT, UUID.randomUUID(), NOW));
    }

    @Test
    void aMalformedUrlIsRefusedAtTheBoundary() {
        CreateGitRepositoryUseCase useCase = new CreateGitRepositoryUseCase(
                new Repositories(), new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(OWNER, TENANT, "https://ops:p@git.example.com/a", "ops", "p", null, NOW));
    }

    /**
     * The ceilings a forged row has to pass: a two-hundred-megabyte request body may carry a "private key"
     * of that size, and the envelope would have sealed, stored and decrypted it forever. The record refuses
     * it at its own constructor - the one place every writer passes - with the username ceiling matching the
     * column the name lands in.
     */
    @Test
    void credentialsPastTheirCeilingsAreRefusedBeforeSealing() {
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase useCase = new CreateGitRepositoryUseCase(
                repositories, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(
                        OWNER, TENANT, "https://git.example.com/a.git", "x".repeat(129), "hunter2", null, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(
                        OWNER, TENANT, "https://git.example.com/a.git", "ops", "p".repeat(4_097), null, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(
                        OWNER, TENANT, "https://git.example.com/a.git", "ops", null, "k".repeat(65_537), NOW));
        assertEquals(0, repositories.rows.size(), "a refused credential writes no row, let alone a sealed one");
    }

    /**
     * Row and event commit together or not at all. Both sides are local database writes, so a bookkeeping
     * failure must not leave the half behind: a repository row the chain does not name is an entry the
     * "who recorded this credential" question can never answer, and an event naming a row that was rolled
     * back is a lie. When the transaction fails the whole create fails - visibly, with the row absent.
     */
    @Test
    void aFailedTransactionLeavesNoRepositoryRowBehindOnCreate() {
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase useCase =
                new CreateGitRepositoryUseCase(repositories, new FakeCipher(), new RecordingAudit(), broken());

        assertThrows(
                IllegalStateException.class,
                () -> useCase.create(OWNER, TENANT, "https://git.example.com/acme.git", "ops", "hunter2", null, NOW));
        assertEquals(0, repositories.rows.size(), "the row rolled back with the event it was to be named by");
    }

    /** The same atomicity on the delete: a failed transaction leaves the row in place, still runnable. */
    @Test
    void aFailedTransactionLeavesTheRepositoryRowBehindOnDelete() {
        Repositories repositories = new Repositories();
        CreateGitRepositoryUseCase create = new CreateGitRepositoryUseCase(
                repositories, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        GitRepository created =
                create.create(OWNER, TENANT, "https://git.example.com/acme.git", "ops", "hunter2", null, NOW);

        RecordingAudit audit = new RecordingAudit();
        DeleteGitRepositoryUseCase delete =
                new DeleteGitRepositoryUseCase(repositories, new Configs(), audit, broken());

        assertThrows(IllegalStateException.class, () -> delete.delete(OWNER, TENANT, created.id(), NOW));
        assertEquals(1, repositories.rows.size(), "the delete rolled back with the event that was to name it");
        assertEquals(0, audit.events.size(), "the chain says nothing about a delete that did not happen");
    }

    private static UnitOfWork broken() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
    }

    /** The config store stands in for the one check this file's deletes now carry: the empty fake says no
     * configuration references anything, which is the shape every case here except the new one wants. */
    static class Configs implements BuildConfigStore {
        List<BuildConfig> byRepository = new ArrayList<>();

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public Optional<BuildConfig> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
            return byRepository;
        }

        @Override
        public void create(BuildConfig config) {
            throw new UnsupportedOperationException("this test writes no configurations");
        }

        @Override
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            throw new UnsupportedOperationException("this test writes no configurations");
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            throw new UnsupportedOperationException("this test deletes no configurations");
        }

        @Override
        public Optional<BuildConfig> findById(UUID id) {
            return Optional.empty();
        }
    }

    static class Repositories implements GitRepositoryStore {
        final Map<UUID, GitRepository> rows = new LinkedHashMap<>();

        @Override
        public List<GitRepository> list(TenantId tenant) {
            return rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public Optional<GitRepository> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id)).filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public Optional<GitRepository> findByUrl(TenantId tenant, String url) {
            return rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.url().equals(url))
                    .findFirst();
        }

        @Override
        public void create(GitRepository repository) {
            if (findByUrl(repository.tenant(), repository.url()).isPresent()) {
                throw new GitRepositoryTakenException("taken: " + repository.url());
            }
            rows.put(repository.id(), repository);
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.remove(id) != null;
        }
    }

    /** Seals to a readable string so an assertion can name what the envelope carries, secrets included here
     * only because this is the fake — the real adapter's shape is its own test's business. */
    static class FakeCipher implements GitRepositoryCipher {
        @Override
        public SealedSecret seal(GitCredentials credentials) {
            return new SealedSecret(
                    "sealed:" + credentials.username() + ":"
                            + (credentials.password() == null ? "" : credentials.password()) + ":"
                            + (credentials.privateKey() == null ? "" : credentials.privateKey()),
                    1);
        }

        @Override
        public GitCredentials open(SealedSecret sealed) {
            String[] parts = sealed.ciphertext().split(":", -1);
            return new GitCredentials(
                    parts[1], parts[2].isEmpty() ? null : parts[2], parts[3].isEmpty() ? null : parts[3]);
        }
    }

    static class RecordingAudit implements AuditRecorder {
        final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
