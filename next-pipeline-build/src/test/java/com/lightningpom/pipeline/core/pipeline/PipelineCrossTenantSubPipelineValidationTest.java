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
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Save-time rules for a sub-pipeline that names a definition owned by another tenant. */
class PipelineCrossTenantSubPipelineValidationTest {

    private static final Instant AT = Instant.parse("2026-11-29T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(AT, ZoneOffset.UTC);
    private static final PipelineFeatures FEATURES =
            new PipelineFeatures(true, true, true, true, true, true, true, true, true, true, true);
    private static final TenantId CALLER = new TenantId(UUID.randomUUID());
    private static final TenantId CALLEE = new TenantId(UUID.randomUUID());

    @Test
    void aForeignDefinitionNeedsACallGrant() {
        Definitions definitions = new Definitions();
        PipelineDefinition callee = definition(CALLEE, "callee", List.of());
        definitions.put(callee);
        PipelineGraphValidator validator = validator(definitions, new Grants());

        assertThrows(
                PipelineGrantInvalidException.class,
                () -> validator.validate(CALLER, draft(callee.id()), UUID.randomUUID()));
    }

    @Test
    void anApprovedCallGrantOnBothMirrorsAllowsTheReference() {
        Definitions definitions = new Definitions();
        PipelineDefinition callee = definition(CALLEE, "callee", List.of());
        definitions.put(callee);
        UUID parentId = UUID.randomUUID();
        Grants grants = new Grants();
        addCallPair(grants, CALLER, CALLEE, parentId, callee.id(), Set.of(PipelineGrant.Scope.CALL), null);

        assertDoesNotThrow(() -> validator(definitions, grants).validate(CALLER, draft(callee.id()), parentId));
    }

    @Test
    void aGrantWithoutCallScopeIsRefused() {
        Definitions definitions = new Definitions();
        PipelineDefinition callee = definition(CALLEE, "callee", List.of());
        definitions.put(callee);
        UUID parentId = UUID.randomUUID();
        Grants grants = new Grants();
        addCallPair(grants, CALLER, CALLEE, parentId, callee.id(), Set.of(PipelineGrant.Scope.TRIGGER), null);

        assertThrows(
                PipelineGrantInvalidException.class,
                () -> validator(definitions, grants).validate(CALLER, draft(callee.id()), parentId));
    }

    @Test
    void anExpiredGrantIsRefused() {
        Definitions definitions = new Definitions();
        PipelineDefinition callee = definition(CALLEE, "callee", List.of());
        definitions.put(callee);
        UUID parentId = UUID.randomUUID();
        Grants grants = new Grants();
        addCallPair(
                grants, CALLER, CALLEE, parentId, callee.id(), Set.of(PipelineGrant.Scope.CALL), AT.minusSeconds(1));

        assertThrows(
                PipelineGrantExpiredException.class,
                () -> validator(definitions, grants).validate(CALLER, draft(callee.id()), parentId));
    }

    @Test
    void aCycleAcrossTheGrantedPairIsRefused() {
        Definitions definitions = new Definitions();
        UUID callerDefinitionId = UUID.randomUUID();
        PipelineSubPipeline back = new PipelineSubPipeline(
                callerDefinitionId.toString(), null, PipelineSubPipeline.Mode.SYNC, Map.of(), Map.of(), Map.of(), true);
        PipelineDefinition callee =
                definition(CALLEE, "callee", List.of(pipelineStage(CALLEE, UUID.randomUUID(), back)));
        PipelineDefinition caller = definition(CALLER, "caller", List.of());
        definitions.put(callee);
        definitions.put(caller);
        UUID calleeId = callee.id();

        Grants grants = new Grants();
        // Caller -> callee is granted.
        addCallPair(grants, CALLER, CALLEE, callerDefinitionId, calleeId, Set.of(PipelineGrant.Scope.CALL), null);
        // Callee -> caller is granted too, so the loop is legal edge by edge and only the cycle check can stop it.
        addCallPair(grants, CALLEE, CALLER, calleeId, callerDefinitionId, Set.of(PipelineGrant.Scope.CALL), null);

        assertThrows(
                PipelineGraphInvalidException.class,
                () -> validator(definitions, grants).validate(CALLER, draft(calleeId), callerDefinitionId));
    }

    private static PipelineGraphValidator validator(Definitions definitions, Grants grants) {
        return new PipelineGraphValidator(
                new PipelineValidator(null, null, null, null, null, null),
                definitions.proxy,
                null,
                grants,
                FEATURES,
                CLOCK);
    }

    private static PipelineDraft draft(UUID childDefinitionId) {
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
                        new PipelineSubPipeline(
                                childDefinitionId.toString(),
                                null,
                                PipelineSubPipeline.Mode.SYNC,
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                true),
                        List.of(),
                        null,
                        null));
        return new PipelineDraft(
                "caller",
                "",
                true,
                List.of(stage),
                new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null));
    }

    private static PipelineDefinition definition(TenantId tenant, String name, List<PipelineStageDefinition> stages) {
        UUID id = UUID.randomUUID();
        return new PipelineDefinition(
                id,
                tenant.value(),
                name,
                "",
                true,
                1,
                1,
                "owner",
                AT,
                "owner",
                AT,
                null,
                stages,
                new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null));
    }

    private static PipelineStageDefinition pipelineStage(TenantId tenant, UUID definitionId, PipelineSubPipeline call) {
        PipelineStageConfig config = PipelineStageConfig.empty();
        return new PipelineStageDefinition(
                UUID.randomUUID(),
                tenant.value(),
                definitionId,
                "back",
                PipelineStageKind.PIPELINE,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                AT,
                AT,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, call, List.of(), null, null));
    }

    private static void addCallPair(
            Grants grants,
            TenantId upstreamTenant,
            TenantId downstreamTenant,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            Set<PipelineGrant.Scope> scopes,
            Instant expiresAt) {
        UUID grantId = UUID.randomUUID();
        grants.put(grant(
                grantId,
                upstreamTenant,
                PipelineGrant.Direction.OUTBOUND,
                downstreamTenant,
                upstreamDefinitionId,
                downstreamDefinitionId,
                scopes,
                expiresAt));
        grants.put(grant(
                grantId,
                downstreamTenant,
                PipelineGrant.Direction.INBOUND,
                upstreamTenant,
                upstreamDefinitionId,
                downstreamDefinitionId,
                scopes,
                expiresAt));
    }

    private static PipelineGrant grant(
            UUID id,
            TenantId tenant,
            PipelineGrant.Direction direction,
            TenantId counterparty,
            UUID upstream,
            UUID downstream,
            Set<PipelineGrant.Scope> scopes,
            Instant expiresAt) {
        return new PipelineGrant(
                id,
                tenant.value(),
                direction,
                counterparty.value(),
                upstream,
                downstream,
                scopes,
                true,
                expiresAt,
                "owner",
                "owner",
                AT,
                AT);
    }

    private static final class Definitions implements InvocationHandler {
        private final Map<String, PipelineDefinition> definitions = new HashMap<>();
        private final PipelineStore proxy = (PipelineStore) Proxy.newProxyInstance(
                PipelineStore.class.getClassLoader(), new Class<?>[] {PipelineStore.class}, this);

        void put(PipelineDefinition definition) {
            definitions.put(definition.tenantId() + ":" + definition.id(), definition);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("findDefinition")) {
                return Optional.ofNullable(definitions.get(args[0] + ":" + args[1]));
            }
            throw new UnsupportedOperationException(method.getName());
        }
    }

    private static final class Grants implements PipelineGrantStore {
        private final List<PipelineGrant> rows = new ArrayList<>();

        void put(PipelineGrant grant) {
            rows.add(grant);
        }

        @Override
        public PipelineGrant create(PipelineGrant grant) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<PipelineGrant> find(UUID tenantId, UUID grantId) {
            return rows.stream()
                    .filter(row -> row.tenantId().equals(tenantId) && row.id().equals(grantId))
                    .findFirst();
        }

        @Override
        public Optional<PipelineGrant> findForUpdate(UUID tenantId, UUID grantId) {
            return find(tenantId, grantId);
        }

        @Override
        public Optional<PipelineGrant> findByScope(
                UUID tenantId,
                PipelineGrant.Direction direction,
                UUID counterpartyTenantId,
                UUID upstreamDefinitionId,
                UUID downstreamDefinitionId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<PipelineGrant> findOutbound(
                UUID tenantId, UUID upstreamDefinitionId, UUID downstreamDefinitionId) {
            return rows.stream()
                    .filter(row -> row.tenantId().equals(tenantId))
                    .filter(row -> row.direction() == PipelineGrant.Direction.OUTBOUND)
                    .filter(row -> row.upstreamDefinitionId().equals(upstreamDefinitionId))
                    .filter(row -> row.downstreamDefinitionId().equals(downstreamDefinitionId))
                    .findFirst();
        }

        @Override
        public Optional<PipelineGrant> findByCounterparty(UUID counterpartyTenantId, UUID grantId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PipelineGrant> findByUpstream(UUID tenantId, UUID counterpartyTenantId, UUID upstreamDefinitionId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PageResult<PipelineGrant> grants(
                UUID tenantId, PipelineGrant.Direction direction, UUID counterpartyTenantId, PageRequest page) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean update(PipelineGrant grant) {
            throw new UnsupportedOperationException();
        }
    }
}
