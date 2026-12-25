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
package com.lightningpom.pipeline.core.pipeline;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PipelineSubPipelineValidationTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final PipelineFeatures FEATURES =
            new PipelineFeatures(true, true, true, true, true, true, true, false, false, false, false);

    @Test
    void explicitRevisionsAndMappingsAreValidatedBeforeSave() {
        PipelineDefinition target = target(null);
        DefinitionStore store = new DefinitionStore(target, null);
        RevisionStore revisions = new RevisionStore();
        revisions.snapshots.put(target.id(), PipelineDefinitionSnapshot.ofAll(target));
        PipelineGraphValidator validator = new PipelineGraphValidator(
                new PipelineValidator(null, null, null, null, null, null), store.proxy, revisions, FEATURES);
        PipelineDraft draft = draft(
                target,
                new PipelineSubPipeline(
                        target.id().toString(),
                        1L,
                        PipelineSubPipeline.Mode.SYNC,
                        Map.of("env", "params.env"),
                        Map.of("digest", "outputs.digest"),
                        Map.of(),
                        true));

        assertDoesNotThrow(() -> validator.validate(TENANT, draft, UUID.randomUUID()));
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                target,
                                new PipelineSubPipeline(
                                        target.id().toString(),
                                        1L,
                                        PipelineSubPipeline.Mode.SYNC,
                                        Map.of("missing", "params.env"),
                                        Map.of(),
                                        Map.of(),
                                        true)),
                        UUID.randomUUID()));
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                target,
                                new PipelineSubPipeline(
                                        target.id().toString(),
                                        1L,
                                        PipelineSubPipeline.Mode.SYNC,
                                        Map.of(),
                                        Map.of("digest", "outputs.digest"),
                                        Map.of(),
                                        true)),
                        UUID.randomUUID()));
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                target,
                                new PipelineSubPipeline(
                                        target.id().toString(),
                                        1L,
                                        PipelineSubPipeline.Mode.SYNC,
                                        Map.of("env", "params.env"),
                                        Map.of("unknown", "outputs.digest"),
                                        Map.of(),
                                        true)),
                        UUID.randomUUID()));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                target,
                                new PipelineSubPipeline(
                                        target.id().toString(),
                                        1L,
                                        PipelineSubPipeline.Mode.SYNC,
                                        Map.of("env", "params.missing"),
                                        Map.of(),
                                        Map.of(),
                                        true)),
                        UUID.randomUUID()));
    }

    @Test
    void missingRevisionsAndRecursiveCyclesAreRefused() {
        PipelineDefinition target = target(null);
        DefinitionStore store = new DefinitionStore(target, null);
        RevisionStore revisions = new RevisionStore();
        PipelineGraphValidator validator = new PipelineGraphValidator(
                new PipelineValidator(null, null, null, null, null, null), store.proxy, revisions, FEATURES);
        assertThrows(
                PipelineFormatUnsupportedException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                target,
                                new PipelineSubPipeline(
                                        target.id().toString(),
                                        99L,
                                        PipelineSubPipeline.Mode.SYNC,
                                        Map.of(),
                                        Map.of(),
                                        Map.of(),
                                        true)),
                        UUID.randomUUID()));

        UUID parentId = UUID.randomUUID();
        PipelineDefinition recursive = target(new PipelineSubPipeline(
                parentId.toString(), null, PipelineSubPipeline.Mode.SYNC, Map.of(), Map.of(), Map.of(), true));
        store.definitions.put(recursive.id(), recursive);
        store.definitions.put(parentId, target);
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator.validate(
                        TENANT,
                        draft(
                                recursive,
                                new PipelineSubPipeline(
                                        recursive.id().toString(),
                                        null,
                                        PipelineSubPipeline.Mode.SYNC,
                                        Map.of(),
                                        Map.of(),
                                        Map.of(),
                                        true)),
                        parentId));
    }

    private static PipelineDraft draft(PipelineDefinition target, PipelineSubPipeline call) {
        PipelineDraft.Stage stage = new PipelineDraft.Stage(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineJson.writeConfig(PipelineStageConfig.empty()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        call,
                        List.of(new PipelineOutput(
                                "digest", PipelineParameter.Type.STRING, "'pending'", false, "", Map.of(), null)),
                        null,
                        null));
        return new PipelineDraft(
                "parent",
                "",
                true,
                List.of(stage),
                new PipelineDefinitionOptions(
                        2,
                        8,
                        100,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        86400,
                        List.of(new PipelineParameter(
                                "env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)),
                        null));
    }

    private static PipelineDefinition target(PipelineSubPipeline recursiveCall) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-28T10:00:00Z");
        PipelineStageConfig config = PipelineStageConfig.empty();
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                id,
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                now,
                now,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, recursiveCall, List.of(), null, null));
        return new PipelineDefinition(
                id,
                TENANT.value(),
                "target",
                "",
                true,
                1,
                1,
                "owner",
                now,
                "owner",
                now,
                null,
                List.of(stage),
                new PipelineDefinitionOptions(
                        2,
                        8,
                        100,
                        PipelineFailurePolicy.STOP_PIPELINE,
                        86400,
                        List.of(new PipelineParameter(
                                "env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)),
                        null));
    }

    private static final class DefinitionStore implements InvocationHandler {
        private final Map<UUID, PipelineDefinition> definitions = new HashMap<>();
        private final PipelineStore proxy;

        private DefinitionStore(PipelineDefinition target, PipelineDefinition parent) {
            definitions.put(target.id(), target);
            if (parent != null) {
                definitions.put(parent.id(), parent);
            }
            proxy = (PipelineStore) Proxy.newProxyInstance(
                    PipelineStore.class.getClassLoader(), new Class<?>[] {PipelineStore.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("findDefinition")) {
                return Optional.ofNullable(definitions.get(args[1]));
            }
            throw new UnsupportedOperationException(method.getName());
        }
    }

    private static final class RevisionStore implements PipelineDefinitionRevisionStore {
        private final Map<UUID, PipelineDefinitionSnapshot> snapshots = new HashMap<>();

        @Override
        public Optional<PipelineDefinitionSnapshot> findSnapshot(UUID tenantId, UUID definitionId, int version) {
            return Optional.ofNullable(snapshots.get(definitionId));
        }

        @Override
        public Optional<PipelineDefinitionRevision> find(UUID tenantId, UUID definitionId, int version) {
            return Optional.empty();
        }

        @Override
        public List<PipelineDefinitionRevision> revisions(
                UUID tenantId, UUID definitionId, Long beforeVersion, int limit, long offset) {
            return List.of();
        }

        @Override
        public int count(UUID tenantId, UUID definitionId, Long beforeVersion) {
            return 0;
        }

        @Override
        public void create(PipelineDefinitionRevision revision) {}

        @Override
        public int deleteOlderThan(UUID tenantId, UUID definitionId, Instant before) {
            return 0;
        }

        @Override
        public int deleteExcess(UUID tenantId, UUID definitionId, int keepLatest) {
            return 0;
        }
    }
}
