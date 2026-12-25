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
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Tenant-local template lifecycle, authorization and instantiation. */
class ManagePipelineTemplatesUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
    private static final Principal OWNER = new Principal("owner", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("observer", TENANT, Set.of(Role.OBSERVER));

    @Test
    void templatesAreVersionedAuditedAndInstantiatedAsFreshDefinitions() {
        MemoryTemplates store = new MemoryTemplates();
        List<String> actions = new ArrayList<>();
        AuditRecorder audit = proxy(AuditRecorder.class, (proxy, method, args) -> {
            if (method.getName().equals("append")) {
                actions.add(((AuditEvent) args[0]).action());
            }
            return null;
        });
        PipelineStore definitions = proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
            case "findDefinitionByName" -> Optional.empty();
            case "createDefinition" -> null;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        ManagePipelinesUseCase pipelines = new ManagePipelinesUseCase(
                definitions, definitions, validator(), audit, NoTransactionUnitOfWork.INSTANCE);
        ManagePipelineTemplatesUseCase templates = new ManagePipelineTemplatesUseCase(
                store, pipelines, validator(), audit, NoTransactionUnitOfWork.INSTANCE);

        PipelineTemplate created = templates.create(OWNER, TENANT, "release", "template", List.of(buildStage()), NOW);
        assertEquals(1, created.templateVersion());
        assertEquals(
                1, templates.list(OWNER, TENANT, null, PageRequest.of(1, 10)).total());
        assertThrows(AuthorizationException.class, () -> templates.view(OBSERVER, TENANT, created.id()));
        assertThrows(
                PipelineConflictException.class,
                () -> templates.update(
                        OWNER, TENANT, created.id(), 2, "release", "template", List.of(buildStage()), NOW));

        PipelineDefinition instantiated = templates.instantiate(
                OWNER, TENANT, created.id(), "release-from-template", null, true, NOW.plusSeconds(1));
        assertEquals("release-from-template", instantiated.name());
        assertEquals(1, instantiated.definitionVersion());
        assertEquals(1, instantiated.nextRunNo());
        assertEquals(List.of("pipeline.template.create", "pipeline.template.instantiate"), actions);
    }

    @Test
    void templatesCanBeUpdatedSavedFromADefinitionAndDeleted() {
        MemoryTemplates store = new MemoryTemplates();
        AuditRecorder audit = proxy(AuditRecorder.class, (proxy, method, args) -> null);
        PipelineDefinition definition = definition();
        PipelineStore definitions = proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
            case "findDefinition" -> Optional.of(definition);
            case "findDefinitionByName" -> Optional.empty();
            case "createDefinition" -> null;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        ManagePipelinesUseCase pipelines = new ManagePipelinesUseCase(
                definitions, definitions, validator(), audit, NoTransactionUnitOfWork.INSTANCE);
        ManagePipelineTemplatesUseCase templates = new ManagePipelineTemplatesUseCase(
                store, pipelines, validator(), audit, NoTransactionUnitOfWork.INSTANCE);

        PipelineTemplate created = templates.create(OWNER, TENANT, "first", null, List.of(buildStage()), NOW);
        PipelineTemplate updated = templates.update(
                OWNER, TENANT, created.id(), 1, "renamed", "updated", List.of(buildStage()), NOW.plusSeconds(1));
        assertEquals(2, updated.templateVersion());
        assertEquals("renamed", updated.name());
        PipelineTemplate saved = templates.saveFromDefinition(
                OWNER, TENANT, definition.id(), "from-definition", null, NOW.plusSeconds(2));
        assertEquals("from-definition", saved.name());
        assertEquals(1, saved.stages().size());
        templates.delete(OWNER, TENANT, created.id(), NOW.plusSeconds(3));
        assertThrows(PipelineNotFoundException.class, () -> templates.view(OWNER, TENANT, created.id()));
        assertEquals(
                1, templates.list(OWNER, TENANT, null, PageRequest.of(1, 10)).total());
    }

    @Test
    void templateNamesDescriptionsStagesAndUniquenessAreValidated() {
        MemoryTemplates store = new MemoryTemplates();
        AuditRecorder audit = proxy(AuditRecorder.class, (proxy, method, args) -> null);
        PipelineStore definitions = proxy(PipelineStore.class, (proxy, method, args) -> Optional.empty());
        ManagePipelineTemplatesUseCase templates = new ManagePipelineTemplatesUseCase(
                store,
                new ManagePipelinesUseCase(
                        definitions, definitions, validator(), audit, NoTransactionUnitOfWork.INSTANCE),
                validator(),
                audit,
                NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                StageRefInvalidException.class,
                () -> templates.create(OWNER, TENANT, " ", null, List.of(buildStage()), NOW));
        assertThrows(
                StageRefInvalidException.class,
                () -> templates.create(OWNER, TENANT, "name", "x".repeat(513), List.of(buildStage()), NOW));
        assertThrows(StageRefInvalidException.class, () -> templates.create(OWNER, TENANT, "name", null, null, NOW));
        templates.create(OWNER, TENANT, "unique", null, List.of(buildStage()), NOW);
        assertThrows(
                PipelineNameTakenException.class,
                () -> templates.create(OWNER, TENANT, "unique", null, List.of(buildStage()), NOW));
        assertThrows(
                AuthorizationException.class,
                () -> templates.create(OBSERVER, TENANT, "forbidden", null, List.of(buildStage()), NOW));
    }

    private static PipelineDefinition definition() {
        UUID definitionId = UUID.randomUUID();
        PipelineStageSnapshot snapshot = buildStage();
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                definitionId,
                snapshot.stageKey(),
                snapshot.kind(),
                snapshot.positionIndex(),
                snapshot.configVersion(),
                snapshot.config(),
                PipelineJson.writeConfig(snapshot.config()),
                snapshot.failurePolicy(),
                snapshot.runIf(),
                snapshot.timeoutSeconds(),
                snapshot.enabled(),
                snapshot.parallelGroup(),
                NOW,
                NOW);
        return new PipelineDefinition(
                definitionId,
                TENANT.value(),
                "source",
                "description",
                true,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                List.of(stage));
    }

    private static PipelineStageSnapshot buildStage() {
        return new PipelineStageSnapshot(
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null);
    }

    private static PipelineValidator validator() {
        TenantId tenant = TENANT;
        UUID repositoryId = UUID.randomUUID();
        BuildConfig build = new BuildConfig(
                UUID.randomUUID(),
                tenant,
                "app",
                repositoryId,
                "main",
                "mvn package",
                List.of("target/app.jar"),
                14,
                NOW,
                "owner",
                NOW,
                "owner");
        GitRepository repository = new GitRepository(
                repositoryId,
                tenant,
                "https://example.test/repo.git",
                "owner",
                new SealedSecret("ciphertext", 1),
                "owner",
                NOW);
        return new PipelineValidator(
                returning(BuildConfigStore.class, build),
                returning(GitRepositoryStore.class, repository),
                returning(ScriptStore.class, Optional.empty()),
                returning(AlertChannelStore.class, Optional.empty()),
                returning(AgentStore.class, Optional.empty()),
                returning(AssetStore.class, Optional.empty()));
    }

    private static <T> T returning(Class<T> type, Object value) {
        return proxy(
                type,
                (proxy, method, args) ->
                        method.getName().equals("find") || method.getName().equals("findById")
                                ? value instanceof Optional<?> optional ? optional : Optional.of(value)
                                : value);
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static final class MemoryTemplates implements PipelineTemplateStore {
        private final Map<UUID, PipelineTemplate> rows = new HashMap<>();

        @Override
        public Optional<PipelineTemplate> find(UUID tenantId, UUID templateId) {
            return Optional.ofNullable(rows.get(templateId))
                    .filter(row -> row.tenantId().equals(tenantId) && row.deletedAt() == null);
        }

        @Override
        public Optional<PipelineTemplate> findByName(UUID tenantId, String name) {
            return rows.values().stream()
                    .filter(row -> row.tenantId().equals(tenantId)
                            && row.deletedAt() == null
                            && row.name().equals(name))
                    .findFirst();
        }

        @Override
        public List<PipelineTemplate> templates(UUID tenantId, String name, int limit, long offset) {
            return rows.values().stream()
                    .filter(row -> row.tenantId().equals(tenantId) && row.deletedAt() == null)
                    .filter(row -> name == null || row.name().contains(name))
                    .skip(offset)
                    .limit(limit)
                    .toList();
        }

        @Override
        public int countTemplates(UUID tenantId, String name) {
            return (int) rows.values().stream()
                    .filter(row -> row.tenantId().equals(tenantId) && row.deletedAt() == null)
                    .filter(row -> name == null || row.name().contains(name))
                    .count();
        }

        @Override
        public void create(PipelineTemplate template) {
            rows.put(template.id(), template);
        }

        @Override
        public boolean update(PipelineTemplate template, long expectedVersion) {
            PipelineTemplate current = rows.get(template.id());
            if (current == null || current.templateVersion() != expectedVersion) {
                return false;
            }
            rows.put(template.id(), template);
            return true;
        }

        @Override
        public boolean softDelete(UUID tenantId, UUID templateId, Instant at) {
            PipelineTemplate current = rows.get(templateId);
            if (current == null || !current.tenantId().equals(tenantId)) {
                return false;
            }
            rows.put(
                    templateId,
                    new PipelineTemplate(
                            current.id(),
                            current.tenantId(),
                            current.name(),
                            current.description(),
                            current.templateVersion(),
                            current.stages(),
                            current.createdBy(),
                            current.updatedBy(),
                            current.createdAt(),
                            at,
                            at));
            return true;
        }
    }
}
