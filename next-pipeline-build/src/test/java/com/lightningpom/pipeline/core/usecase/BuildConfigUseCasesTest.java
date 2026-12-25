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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigNameTakenException;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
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
import org.junit.jupiter.api.Test;

/**
 * The configuration layer's own rules: the repository reference is checked at the boundary, the name is
 * the handle, operators and owners write while observers read, and every write lands on the chain under
 * the config verb.
 */
class BuildConfigUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e1"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final UUID REPOSITORY = UUID.randomUUID();

    @Test
    void anOperatorRecordsAConfigAndTheChainNamesIt() {
        RecordingAudit audit = new RecordingAudit();
        Configs configs = new Configs();
        CreateBuildConfigUseCase useCase =
                new CreateBuildConfigUseCase(configs, repositories(), audit, NoTransactionUnitOfWork.INSTANCE);

        BuildConfig created = useCase.create(
                OPERATOR,
                TENANT,
                " widget-main ",
                REPOSITORY,
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                NOW);

        assertEquals("widget-main", created.name());
        assertEquals(1, configs.rows.size());
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("build.config.create", event.action());
        assertEquals("config/" + created.id(), event.target());
        assertEquals("name=widget-main repository=" + REPOSITORY + " branch=main", event.detail());
    }

    @Test
    void aRepositoryTheTenantHasNotRecordedIsRefusedBeforeAnythingIsWritten() {
        Configs configs = new Configs();
        CreateBuildConfigUseCase useCase = new CreateBuildConfigUseCase(
                configs, repositories(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                GitRepositoryNotFoundException.class,
                () -> useCase.create(
                        OPERATOR,
                        TENANT,
                        "widget-main",
                        UUID.randomUUID(),
                        "main",
                        "mvn -B package",
                        List.of("target/app.jar"),
                        14,
                        NOW));
        assertEquals(0, configs.rows.size(), "a refused create writes no row");
    }

    @Test
    void observersReadAndWriteNothing() {
        Configs configs = new Configs();
        ListBuildConfigsUseCase list = new ListBuildConfigsUseCase(configs);
        CreateBuildConfigUseCase create = new CreateBuildConfigUseCase(
                configs, repositories(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        DeleteBuildConfigUseCase delete =
                new DeleteBuildConfigUseCase(configs, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        create.create(
                OWNER, TENANT, "widget-main", REPOSITORY, "main", "mvn -B package", List.of("target/app.jar"), 14, NOW);
        assertEquals(1, list.list(OPERATOR, TENANT).size());
        assertThrows(AuthorizationException.class, () -> list.list(OBSERVER, TENANT));
        assertThrows(
                AuthorizationException.class,
                () -> create.create(OBSERVER, TENANT, "other", REPOSITORY, "main", "x", List.of("a"), 14, NOW));
        UUID id = configs.rows.values().iterator().next().id();
        assertThrows(AuthorizationException.class, () -> delete.delete(OBSERVER, TENANT, id, NOW));
    }

    @Test
    void anUpdateWithAStaleSnapshotLosesAndSaysSo() {
        Configs configs = new Configs();
        CreateBuildConfigUseCase create = new CreateBuildConfigUseCase(
                configs, repositories(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        UpdateBuildConfigUseCase update = new UpdateBuildConfigUseCase(
                configs, repositories(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        BuildConfig created = create.create(
                OWNER, TENANT, "widget-main", REPOSITORY, "main", "mvn -B package", List.of("target/app.jar"), 14, NOW);
        BuildConfig edited = update.update(
                OWNER,
                TENANT,
                created.id(),
                "widget-main",
                REPOSITORY,
                "release/1.x",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                NOW,
                NOW.plusSeconds(30));

        assertEquals("release/1.x", edited.branch());
        assertThrows(
                IllegalStateException.class,
                () -> update.update(
                        OWNER,
                        TENANT,
                        created.id(),
                        "widget-main",
                        REPOSITORY,
                        "main",
                        "mvn -B package",
                        List.of("target/app.jar"),
                        14,
                        NOW,
                        NOW.plusSeconds(60)),
                "the snapshot the first update already consumed is stale");
    }

    @Test
    void deleteNamesTheConfigItRemovedAndRefusesAnUnknownId() {
        RecordingAudit audit = new RecordingAudit();
        Configs configs = new Configs();
        CreateBuildConfigUseCase create = new CreateBuildConfigUseCase(
                configs, repositories(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        DeleteBuildConfigUseCase delete =
                new DeleteBuildConfigUseCase(configs, audit, NoTransactionUnitOfWork.INSTANCE);

        BuildConfig created = create.create(
                OWNER, TENANT, "widget-main", REPOSITORY, "main", "mvn -B package", List.of("target/app.jar"), 14, NOW);
        delete.delete(OWNER, TENANT, created.id(), NOW);

        // This file's audit records only what the delete wrote - the create ran on its own recorder above.
        assertEquals(1, audit.events.size());
        assertEquals("build.config.delete", audit.events.getFirst().action());
        assertThrows(BuildConfigNotFoundException.class, () -> delete.delete(OWNER, TENANT, created.id(), NOW));
    }

    @Test
    void aRepositoryAConfigurationStillNamesIsNotForgotten() {
        Configs configs = new Configs();
        CreateBuildConfigUseCase create = new CreateBuildConfigUseCase(
                configs, repositories(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        create.create(
                OWNER, TENANT, "widget-main", REPOSITORY, "main", "mvn -B package", List.of("target/app.jar"), 14, NOW);

        assertTrue(
                !configs.byRepository(REPOSITORY).isEmpty(),
                "the fake's by-repository read is what the delete consults");
        assertThrows(
                BuildRepositoryInUseException.class,
                () -> new DeleteGitRepositoryUseCase(
                                configs.repos(), configs, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE)
                        .delete(OWNER, TENANT, REPOSITORY, NOW));
    }

    private static GitRepositoryStore repositories() {
        return new GitRepositoryStore() {
            private final Map<UUID, GitRepository> rows = new LinkedHashMap<>();

            {
                rows.put(
                        REPOSITORY,
                        new GitRepository(
                                REPOSITORY,
                                TENANT,
                                "https://git.example.com/acme.git",
                                "ops",
                                new SealedSecret("sealed", 1),
                                "owner-1",
                                NOW));
            }

            @Override
            public List<GitRepository> list(TenantId tenant) {
                return List.copyOf(rows.values());
            }

            @Override
            public Optional<GitRepository> find(TenantId tenant, UUID id) {
                return Optional.ofNullable(rows.get(id));
            }

            @Override
            public Optional<GitRepository> findByUrl(TenantId tenant, String url) {
                return rows.values().stream()
                        .filter(row -> row.url().equals(url))
                        .findFirst();
            }

            @Override
            public void create(GitRepository repository) {
                rows.put(repository.id(), repository);
            }

            @Override
            public boolean delete(TenantId tenant, UUID id) {
                return rows.remove(id) != null;
            }
        };
    }

    static class Configs implements BuildConfigStore {
        final Map<UUID, BuildConfig> rows = new LinkedHashMap<>();
        final List<BuildConfig> byRepositoryList = new ArrayList<>();

        List<BuildConfig> byRepository(UUID repositoryId) {
            return rows.values().stream()
                    .filter(row -> row.repositoryId().equals(repositoryId))
                    .toList();
        }

        GitRepositoryStore repos() {
            return repositories();
        }

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.copyOf(rows.values());
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<BuildConfig> findByName(TenantId tenant, String name) {
            return rows.values().stream().filter(row -> row.name().equals(name)).findFirst();
        }

        @Override
        public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
            return byRepository(repositoryId);
        }

        @Override
        public void create(BuildConfig config) {
            if (findByName(config.tenant(), config.name()).isPresent()) {
                throw new BuildConfigNameTakenException("taken: " + config.name());
            }
            rows.put(config.id(), config);
        }

        @Override
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            BuildConfig current = rows.get(config.id());
            if (current == null || !current.updatedAt().equals(expectedUpdatedAt)) {
                return false;
            }
            rows.put(config.id(), config);
            return true;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.remove(id) != null;
        }

        @Override
        public Optional<BuildConfig> findById(UUID id) {
            return list(TenantId.STANDALONE).stream()
                    .filter(config -> config.id().equals(id))
                    .findFirst();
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
