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
package com.lightningpom.pipeline.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.usecase.CreateBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.DeleteBuildConfigUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildConfigsUseCase;
import com.lightningpom.pipeline.core.usecase.RecordingAudit;
import com.lightningpom.pipeline.core.usecase.UpdateBuildConfigUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The controller's own layer, without a servlet context: one test class per shape this controller adds on
 * top of the use cases — request-record parsing, the id extraction from the path and the view shape. Runs
 * in both profiles, which is also what keeps the cluster coverage floor honest for a controller whose HTTP
 * test is standalone-delivery.
 */
class BuildConfigControllerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OPERATOR = new Principal("op-1", TENANT, Set.of(Role.OPERATOR));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final UUID REPOSITORY = UUID.randomUUID();

    @Test
    void createParsesTheBodyAndAnswersTheViewWithoutBookkeepingLies() {
        Configs configs = new Configs();
        BuildConfigController controller = controller(configs);

        BuildConfigController.ConfigView view = controller.create(
                OPERATOR,
                new BuildConfigController.SaveConfig(
                        "widget-main",
                        REPOSITORY.toString(),
                        "main",
                        "mvn -B package",
                        "SHELL",
                        null,
                        null,
                        List.of("target/app.jar", "dist"),
                        14,
                        null));

        assertEquals("widget-main", view.name());
        assertEquals("main", view.branch());
        assertEquals(List.of("target/app.jar", "dist"), view.artifactPaths());
        assertEquals(14, view.retentionDays());
        assertEquals(1, configs.rows.size());
    }

    @Test
    void aRepositoryTheTenantDoesNotHaveRefusesTheCreate() {
        BuildConfigController controller = controller(new Configs());

        assertThrows(
                GitRepositoryNotFoundException.class,
                () -> controller.create(
                        OPERATOR,
                        new BuildConfigController.SaveConfig(
                                "widget-main",
                                UUID.randomUUID().toString(),
                                "main",
                                "mvn",
                                "SHELL",
                                null,
                                null,
                                List.of("a"),
                                14,
                                null)));
    }

    @Test
    void updateAndDeleteTakeTheIdFromThePath() {
        Configs configs = new Configs();
        BuildConfigController controller = controller(configs);
        BuildConfigController.ConfigView created = controller.create(
                OPERATOR,
                new BuildConfigController.SaveConfig(
                        "widget-main",
                        REPOSITORY.toString(),
                        "main",
                        "mvn",
                        "SHELL",
                        null,
                        null,
                        List.of("a"),
                        14,
                        null));

        BuildConfigController.ConfigView edited = controller.update(
                OPERATOR,
                created.id().toString(),
                new BuildConfigController.SaveConfig(
                        "widget-main",
                        REPOSITORY.toString(),
                        "release/1.x",
                        "mvn",
                        "SHELL",
                        null,
                        null,
                        List.of("a"),
                        14,
                        created.updatedAtEpochMillis()));
        assertEquals("release/1.x", edited.branch());

        controller.delete(OPERATOR, created.id().toString());
        assertEquals(0, configs.rows.size());
        assertThrows(
                BuildConfigNotFoundException.class,
                () -> controller.delete(OPERATOR, created.id().toString()));
    }

    private static BuildConfigController controller(Configs configs) {
        return new BuildConfigController(
                new CreateBuildConfigUseCase(configs, repositories(), new RecordingAudit(), new DirectUnitOfWork()),
                new ListBuildConfigsUseCase(configs),
                new UpdateBuildConfigUseCase(configs, repositories(), new RecordingAudit(), new DirectUnitOfWork()),
                new DeleteBuildConfigUseCase(configs, new RecordingAudit(), new DirectUnitOfWork()),
                Clock.systemUTC());
    }

    private static GitRepositoryStore repositories() {
        return new GitRepositoryStore() {
            @Override
            public List<GitRepository> list(TenantId tenant) {
                return List.of();
            }

            @Override
            public Optional<GitRepository> find(TenantId tenant, UUID id) {
                // Only the one repository this fixture mints exists; a stranger id is absent, which is the
                // shape the refusal test asks for.
                if (!id.equals(REPOSITORY)) {
                    return Optional.empty();
                }
                return Optional.of(new GitRepository(
                        id,
                        tenant,
                        "https://git.example.com/a.git",
                        "ops",
                        new SealedSecret("sealed", 1),
                        "op-1",
                        NOW));
            }

            @Override
            public Optional<GitRepository> findByUrl(TenantId tenant, String url) {
                return Optional.empty();
            }

            @Override
            public void create(GitRepository repository) {}

            @Override
            public boolean delete(TenantId tenant, UUID id) {
                return true;
            }
        };
    }

    static class Configs implements BuildConfigStore {
        final Map<UUID, BuildConfig> rows = new LinkedHashMap<>();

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
            return Optional.empty();
        }

        @Override
        public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
            return List.of();
        }

        @Override
        public void create(BuildConfig config) {
            rows.put(config.id(), config);
        }

        @Override
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            BuildConfig current = rows.get(config.id());
            // Millis comparison: the column stores millis, so nanosecond residue on an Instant.now() must
            // not turn every real update into a lost race.
            if (current == null || current.updatedAt().toEpochMilli() != expectedUpdatedAt.toEpochMilli()) {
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
        @Override
        public void append(AuditEvent event) {}

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    static final class DirectUnitOfWork implements UnitOfWork {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    }
}
