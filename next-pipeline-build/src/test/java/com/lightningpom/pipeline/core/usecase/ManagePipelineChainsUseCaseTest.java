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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineChainConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainCycleException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainLimitExceededException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineChainValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineMatrix;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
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

/** Chain configuration rules: tenant scope, graph bounds, payload safety and audit. */
class ManagePipelineChainsUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

    @Test
    void createsAValidatedSameTenantEdgeAndAuditsIt() {
        Fixture fixture = new Fixture();
        PipelineDefinition upstream = fixture.definition(
                "upstream",
                List.of(new PipelineParameter("env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)));
        PipelineDefinition downstream = fixture.definition(
                "downstream",
                List.of(new PipelineParameter("env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)));
        fixture.addDefinitions(upstream, downstream);

        PipelineChainTrigger created = fixture.useCase.create(
                OWNER,
                TENANT,
                upstream.id(),
                request(downstream.id(), Map.of("env", "params.env"), "params.env == 'prod'"),
                NOW);

        assertEquals(upstream.id(), created.upstreamDefinitionId());
        assertEquals(downstream.id(), created.downstreamDefinitionId());
        assertEquals(PipelineChainTrigger.OnBusy.SKIP, created.onBusy());
        assertEquals(3600, created.queueTtlSeconds());
        assertEquals(List.of("pipeline.chain.create"), fixture.audit.actions());
    }

    @Test
    void rejectsCyclesIncludingDisabledEdgesAndFanLimits() {
        Fixture fixture = new Fixture();
        PipelineDefinition first = fixture.definition("first", List.of());
        PipelineDefinition second = fixture.definition("second", List.of());
        PipelineDefinition third = fixture.definition("third", List.of());
        fixture.addDefinitions(first, second, third);
        fixture.chains.graph = List.of(chain(first, second.id(), false));

        assertThrows(
                PipelineChainCycleException.class,
                () -> fixture.useCase.create(OWNER, TENANT, second.id(), request(first.id(), Map.of(), null), NOW));

        List<PipelineChainTrigger> full = new ArrayList<>();
        for (int index = 0; index < PipelineChainValidator.MAX_OUT_EDGES; index++) {
            full.add(chain(first, UUID.randomUUID(), false));
        }
        fixture.chains.graph = full;
        assertThrows(
                PipelineChainLimitExceededException.class,
                () -> fixture.useCase.create(OWNER, TENANT, first.id(), request(third.id(), Map.of(), null), NOW));
    }

    @Test
    void rejectsSecretPayloadsUnknownTargetsAndMissingRevisions() {
        Fixture fixture = new Fixture();
        PipelineDefinition upstream = fixture.definition(
                "upstream",
                List.of(new PipelineParameter(
                        "token", PipelineParameter.Type.SECRET, false, null, List.of(), "", false)));
        PipelineDefinition downstream = fixture.definition(
                "downstream",
                List.of(new PipelineParameter(
                        "env", PipelineParameter.Type.STRING, false, null, List.of(), "", false)));
        fixture.addDefinitions(upstream, downstream);

        assertThrows(
                PipelineConditionInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER,
                        TENANT,
                        upstream.id(),
                        request(downstream.id(), Map.of("env", "params.token"), null),
                        NOW));
        assertThrows(
                PipelineChainInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER, TENANT, upstream.id(), request(downstream.id(), Map.of("missing", "'x'"), null), NOW));
        assertThrows(
                PipelineChainInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER,
                        TENANT,
                        upstream.id(),
                        new ManagePipelineChainsUseCase.ChainRequest(
                                downstream.id(), 99, Map.of(), null, null, null, null, null, null),
                        NOW));
        fixture.revisions.snapshot = new PipelineDefinitionSnapshot(
                "old-downstream",
                "",
                true,
                1,
                List.of(),
                false,
                new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null));
        assertThrows(
                PipelineChainInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER,
                        TENANT,
                        upstream.id(),
                        new ManagePipelineChainsUseCase.ChainRequest(
                                downstream.id(), 1, Map.of("env", "'prod'"), null, null, null, null, null, null),
                        NOW.plusSeconds(1)));
        PipelineOutput secret = new PipelineOutput(
                "token",
                PipelineParameter.Type.SECRET,
                "outputs.token",
                false,
                "",
                Map.of(),
                PipelineMatrix.Collect.LIST);
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                upstream.id(),
                "build",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                "{}",
                PipelineFailurePolicy.STOP_PIPELINE,
                com.lightningpom.pipeline.core.pipeline.PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                NOW,
                NOW,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, null, List.of(secret), null, null));
        fixture.definitions.rows.put(
                upstream.id(),
                new PipelineDefinition(
                        upstream.id(),
                        TENANT.value(),
                        upstream.name(),
                        "",
                        true,
                        1,
                        1,
                        "owner",
                        NOW,
                        "owner",
                        NOW,
                        null,
                        List.of(stage),
                        upstream.options()));
        assertThrows(
                PipelineChainInvalidException.class,
                () -> fixture.useCase.create(
                        OWNER,
                        TENANT,
                        upstream.id(),
                        request(downstream.id(), Map.of("env", "outputs.token.value"), null),
                        NOW.plusSeconds(2)));
    }

    @Test
    void restoresADeletedEdgeIdentityAndRefusesDuplicateOrObserverWrites() {
        Fixture fixture = new Fixture();
        PipelineDefinition upstream = fixture.definition(
                "upstream",
                List.of(new PipelineParameter("env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)));
        PipelineDefinition downstream = fixture.definition("downstream", List.of());
        fixture.addDefinitions(upstream, downstream);
        PipelineChainTrigger deleted = new PipelineChainTrigger(
                UUID.randomUUID(),
                TENANT.value(),
                upstream.id(),
                downstream.id(),
                null,
                Map.of(),
                PipelineChainTrigger.OnStatus.SUCCEEDED,
                null,
                PipelineChainTrigger.OnBusy.SKIP,
                3600,
                null,
                false,
                "owner",
                NOW.minusSeconds(10),
                "owner",
                NOW.minusSeconds(10),
                NOW.minusSeconds(5));
        fixture.chains.byEdge = deleted;

        PipelineChainTrigger restored =
                fixture.useCase.create(OWNER, TENANT, upstream.id(), request(downstream.id(), Map.of(), null), NOW);
        assertEquals(deleted.id(), restored.id());
        assertNull(restored.deletedAt());
        assertSame(restored, fixture.chains.created);
        assertThrows(
                AuthorizationException.class,
                () -> fixture.useCase.create(
                        OBSERVER, TENANT, upstream.id(), request(downstream.id(), Map.of(), null), NOW));

        fixture.chains.byEdge = restored;
        assertThrows(
                PipelineChainConflictException.class,
                () -> fixture.useCase.create(
                        OWNER, TENANT, upstream.id(), request(downstream.id(), Map.of(), null), NOW.plusSeconds(1)));
    }

    private static ManagePipelineChainsUseCase.ChainRequest request(
            UUID downstream, Map<String, String> mapping, String when) {
        return new ManagePipelineChainsUseCase.ChainRequest(
                downstream, null, mapping, null, when, null, null, null, null);
    }

    private static PipelineChainTrigger chain(PipelineDefinition upstream, UUID downstream, boolean enabled) {
        return new PipelineChainTrigger(
                UUID.randomUUID(),
                TENANT.value(),
                upstream.id(),
                downstream,
                null,
                Map.of(),
                PipelineChainTrigger.OnStatus.SUCCEEDED,
                null,
                PipelineChainTrigger.OnBusy.SKIP,
                3600,
                null,
                enabled,
                "owner",
                NOW,
                "owner",
                NOW,
                null);
    }

    private static final class Fixture {
        private final Definitions definitions = new Definitions();
        private final Chains chains = new Chains();
        private final Revisions revisions = new Revisions();
        private final Grants grants = new Grants();
        private final RecordingAudit audit = new RecordingAudit();
        private final ManagePipelineChainsUseCase useCase = new ManagePipelineChainsUseCase(
                chains.proxy,
                definitions.proxy,
                definitions.proxy,
                revisions.proxy,
                grants.proxy,
                features(),
                audit,
                NoTransactionUnitOfWork.INSTANCE);

        private void addDefinitions(PipelineDefinition... definitions) {
            for (PipelineDefinition definition : definitions) {
                this.definitions.rows.put(definition.id(), definition);
            }
        }

        private PipelineDefinition definition(String name, List<PipelineParameter> parameters) {
            return new PipelineDefinition(
                    UUID.randomUUID(),
                    TENANT.value(),
                    name,
                    "",
                    true,
                    1,
                    1,
                    "owner",
                    NOW,
                    "owner",
                    NOW,
                    null,
                    List.of(),
                    new PipelineDefinitionOptions(
                            2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, parameters, null));
        }

        private static PipelineFeatures features() {
            return new PipelineFeatures(true, true, true, true, false, false, true, true, false, false, false);
        }
    }

    private static final class Definitions implements InvocationHandler {
        private final Map<UUID, PipelineDefinition> rows = new HashMap<>();
        private final PipelineStore proxy = proxy(PipelineStore.class, this);

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("findDefinition")) {
                return Optional.ofNullable(rows.get(args[1]))
                        .filter(row -> row.tenantId().equals(args[0]));
            }
            throw new UnsupportedOperationException(method.getName());
        }
    }

    private static final class Chains implements InvocationHandler {
        private final Map<UUID, PipelineChainTrigger> rows = new HashMap<>();
        private final PipelineChainStore proxy = proxy(PipelineChainStore.class, this);
        private List<PipelineChainTrigger> graph = List.of();
        private PipelineChainTrigger byEdge;
        private PipelineChainTrigger created;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "graph" -> graph;
                case "findByEdge" -> Optional.ofNullable(byEdge);
                case "create" -> {
                    created = (PipelineChainTrigger) args[0];
                    rows.put(created.id(), created);
                    yield created;
                }
                case "find" ->
                    Optional.ofNullable(rows.get(args[1]))
                            .filter(row -> row.tenantId().equals(args[0]));
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    private static final class Grants implements InvocationHandler {
        private final PipelineGrantStore proxy = proxy(PipelineGrantStore.class, this);
        private final Map<UUID, PipelineGrant> rows = new HashMap<>();

        void put(PipelineGrant grant) {
            rows.put(grant.id(), grant);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "find" ->
                    Optional.ofNullable(rows.get(args[1]))
                            .filter(g -> g.tenantId().equals(args[0]));
                case "findByCounterparty" ->
                    Optional.ofNullable(rows.get(args[1]))
                            .filter(g -> g.counterpartyTenantId().equals(args[0]));
                case "findByScope" ->
                    rows.values().stream()
                            .filter(g -> g.tenantId().equals(args[0])
                                    && g.direction() == args[1]
                                    && g.counterpartyTenantId().equals(args[2])
                                    && g.upstreamDefinitionId().equals(args[3])
                                    && g.downstreamDefinitionId().equals(args[4]))
                            .findFirst();
                case "liveTowards" ->
                    rows.values().stream()
                            .filter(g -> g.tenantId().equals(args[0])
                                    && g.counterpartyTenantId().equals(args[1]))
                            .toList();
                case "create" -> {
                    PipelineGrant grant = (PipelineGrant) args[0];
                    rows.put(grant.id(), grant);
                    yield grant;
                }
                case "update" -> {
                    PipelineGrant grant = (PipelineGrant) args[0];
                    rows.put(grant.id(), grant);
                    yield true;
                }
                case "grants" -> PageResult.of(List.of(), 0, (PageRequest) args[3]);
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    private static final class Revisions implements InvocationHandler {
        private final PipelineDefinitionRevisionStore proxy = proxy(PipelineDefinitionRevisionStore.class, this);
        private PipelineDefinitionSnapshot snapshot;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("findSnapshot")) {
                return Optional.ofNullable(snapshot);
            }
            throw new UnsupportedOperationException(method.getName());
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
