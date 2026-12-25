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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantExpiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantRequiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class RunPipelineUseCaseCrossTenantTest {

    private static final Instant NOW = Instant.parse("2026-11-30T10:00:00Z");
    private static final PipelineFeatures FEATURES =
            new PipelineFeatures(true, true, true, true, true, true, true, true, true, true, true);

    @Test
    void createsTheChildInTheCalleeTenantAndLinksItInTheSameUnitOfWork() {
        Harness harness = new Harness();

        PipelineStartResult result = harness.start(harness.parent, "sub:parent:stage:instance", NOW);

        assertFalse(result.replayed());
        PipelineRun child = result.run();
        assertEquals(harness.childTenant.value(), child.tenantId());
        assertNull(child.execution().parentRunId());
        assertNull(child.execution().parentStageRunId());
        assertEquals(child.id(), child.execution().rootRunId());
        assertEquals(1, child.execution().callDepth());
        assertEquals("pipeline:" + harness.parent.parentRunId(), child.triggeredBy());
        PipelineCrossTenantRunLink link = harness.links.get(harness.parent.parentStageRunId());
        assertEquals(child.id(), link.childRunId());
        assertEquals(harness.childTenant.value(), link.childTenantId());
        assertEquals(PipelineCrossTenantRunLink.Mode.SYNC, link.mode());
        assertEquals(1, harness.audit.size());
        assertEquals(
                harness.childTenant.value(), harness.audit.getFirst().tenant().value());
        assertEquals(
                "pipeline:" + harness.parent.parentRunId(),
                harness.audit.getFirst().actor());
    }

    @Test
    void revocationBlocksNewSubmissionsButNotIdempotentReplay() {
        Harness harness = new Harness();
        PipelineStartResult first = harness.start(harness.parent, "sub:parent:stage:instance", NOW);
        harness.revoke();

        PipelineStartResult replay = harness.start(harness.parent, "sub:parent:stage:instance", NOW.plusSeconds(1));
        assertTrue(replay.replayed());
        assertEquals(first.run().id(), replay.run().id());

        RunPipelineUseCase.CrossTenantParent otherStage = new RunPipelineUseCase.CrossTenantParent(
                harness.parent.parentTenantId(),
                harness.parent.parentRunId(),
                UUID.randomUUID(),
                harness.parent.parentDefinitionId(),
                harness.parent.grantId(),
                "instance-2",
                1,
                0,
                PipelineCrossTenantRunLink.Mode.SYNC);
        assertThrows(
                PipelineGrantRequiredException.class,
                () -> harness.start(otherStage, "sub:parent:other-stage:instance-2", NOW.plusSeconds(2)));
        assertEquals(1, harness.runs.size());
    }

    @Test
    void anExistingLinkReplaysTheSameChildButRejectsAnotherCallShape() {
        Harness harness = new Harness();
        PipelineStartResult first = harness.start(harness.parent, "sub:parent:stage:instance", NOW);
        harness.revoke();

        PipelineStartResult replay = harness.start(harness.parent, "sub:parent:stage:instance", NOW.plusSeconds(1));
        assertTrue(replay.replayed());
        assertEquals(first.run().id(), replay.run().id());

        RunPipelineUseCase.CrossTenantParent otherMode = new RunPipelineUseCase.CrossTenantParent(
                harness.parent.parentTenantId(),
                harness.parent.parentRunId(),
                harness.parent.parentStageRunId(),
                harness.parent.parentDefinitionId(),
                harness.parent.grantId(),
                harness.parent.instanceKey(),
                harness.parent.callDepth(),
                harness.parent.chainDepth(),
                PipelineCrossTenantRunLink.Mode.ASYNC);
        assertThrows(
                PipelineConflictException.class,
                () -> harness.start(otherMode, "sub:parent:stage:instance", NOW.plusSeconds(2)));
        assertEquals(1, harness.runs.size());
    }

    @Test
    void anExpiredGrantIsRefusedBeforeAChildRunIsCreated() {
        Harness harness = new Harness();
        harness.expire();

        assertThrows(
                PipelineGrantExpiredException.class,
                () -> harness.start(harness.parent, "sub:parent:stage:instance", NOW));
        assertTrue(harness.runs.isEmpty());
        assertTrue(harness.links.isEmpty());
    }

    private static final class Harness {
        private final TenantId childTenant = new TenantId(UUID.randomUUID());
        private final UUID parentTenant = UUID.randomUUID();
        private final UUID parentRun = UUID.randomUUID();
        private final UUID parentStage = UUID.randomUUID();
        private final UUID parentDefinition = UUID.randomUUID();
        private final UUID grantId = UUID.randomUUID();
        private final Map<UUID, PipelineRun> runs = new HashMap<>();
        private final Map<UUID, PipelineCrossTenantRunLink> links = new HashMap<>();
        private final Map<String, PipelineGrant> grants = new HashMap<>();
        private final List<AuditEvent> audit = new ArrayList<>();
        private final PipelineDefinition definition;
        private final RunPipelineUseCase.CrossTenantParent parent;
        private final RunPipelineUseCase useCase;

        private Harness() {
            definition = new PipelineDefinition(
                    UUID.randomUUID(),
                    childTenant.value(),
                    "callee",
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
                    PipelineDefinitionOptions.v2Defaults());
            grants.put(
                    grantKey(parentTenant, grantId),
                    grant(
                            parentTenant,
                            childTenant.value(),
                            PipelineGrant.Direction.OUTBOUND,
                            parentDefinition,
                            definition.id(),
                            NOW.plusSeconds(3600)));
            grants.put(
                    grantKey(childTenant.value(), grantId),
                    grant(
                            childTenant.value(),
                            parentTenant,
                            PipelineGrant.Direction.INBOUND,
                            parentDefinition,
                            definition.id(),
                            NOW.plusSeconds(3600)));
            parent = new RunPipelineUseCase.CrossTenantParent(
                    parentTenant,
                    parentRun,
                    parentStage,
                    parentDefinition,
                    grantId,
                    "instance",
                    1,
                    0,
                    PipelineCrossTenantRunLink.Mode.SYNC);
            PipelineStore store = proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
                case "findDefinition" -> Optional.of(definition);
                case "findRun" -> Optional.ofNullable(runs.get((UUID) args[1]));
                case "findRunByIdempotency" ->
                    runs.values().stream()
                            .filter(run -> run.tenantId().equals(args[0]))
                            .filter(run -> run.definitionId().equals(args[1]))
                            .filter(run -> run.idempotencyKey().equals(args[2]))
                            .findFirst();
                case "createRun" -> {
                    PipelineRun requested = (PipelineRun) args[1];
                    runs.put(requested.id(), requested);
                    yield new PipelineRunCreation(requested, false);
                }
                case "activeRun" -> Optional.empty();
                default -> throw new UnsupportedOperationException(method.getName());
            });
            PipelineGrantStore grantStore =
                    proxy(PipelineGrantStore.class, (proxy, method, args) -> switch (method.getName()) {
                        case "find", "findForUpdate" ->
                            Optional.ofNullable(grants.get(grantKey((UUID) args[0], (UUID) args[1])));
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            PipelineCrossTenantRunLinkStore linkStore =
                    proxy(PipelineCrossTenantRunLinkStore.class, (proxy, method, args) -> switch (method.getName()) {
                        case "find" -> Optional.ofNullable(links.get((UUID) args[2]));
                        case "link" -> {
                            PipelineCrossTenantRunLink incoming = (PipelineCrossTenantRunLink) args[0];
                            PipelineCrossTenantRunLink existing = links.get(incoming.parentStageRunId());
                            if (existing != null) {
                                if (!existing.childRunId().equals(incoming.childRunId())
                                        || !existing.grantId().equals(incoming.grantId())
                                        || existing.mode() != incoming.mode()
                                        || !existing.instanceKey().equals(incoming.instanceKey())) {
                                    throw new PipelineConflictException(
                                            "cross-tenant run link conflicts with an existing relationship", null);
                                }
                                yield existing;
                            }
                            links.put(incoming.parentStageRunId(), incoming);
                            yield incoming;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            AuditRecorder recorder = proxy(AuditRecorder.class, (proxy, method, args) -> {
                audit.add((AuditEvent) args[0]);
                return null;
            });
            useCase = new RunPipelineUseCase(new RunPipelineDeps(
                    store,
                    store,
                    store,
                    new PipelineValidator(null, null, null, null, null, null),
                    recorder,
                    new UnitOfWork() {
                        @Override
                        public <T> T run(Supplier<T> work) {
                            return work.get();
                        }
                    },
                    Duration.ofSeconds(60),
                    Duration.ofSeconds(60),
                    false,
                    FEATURES,
                    null,
                    1000,
                    grantStore,
                    linkStore));
        }

        private PipelineStartResult start(RunPipelineUseCase.CrossTenantParent call, String key, Instant now) {
            PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);
            return useCase.startCrossTenantSubPipeline(
                    childTenant,
                    definition.id(),
                    snapshot,
                    PipelineJson.writeSnapshot(snapshot),
                    Map.of(),
                    5,
                    key,
                    call,
                    now);
        }

        private void revoke() {
            replaceGrant(parentTenant, false, NOW.plusSeconds(3600));
            replaceGrant(childTenant.value(), false, NOW.plusSeconds(3600));
        }

        private void expire() {
            replaceGrant(parentTenant, true, NOW.minusSeconds(1));
            replaceGrant(childTenant.value(), true, NOW.minusSeconds(1));
        }

        private void replaceGrant(UUID tenantId, boolean enabled, Instant expiresAt) {
            grants.put(
                    grantKey(tenantId, grantId),
                    grant(
                            tenantId,
                            tenantId.equals(parentTenant) ? childTenant.value() : parentTenant,
                            tenantId.equals(parentTenant)
                                    ? PipelineGrant.Direction.OUTBOUND
                                    : PipelineGrant.Direction.INBOUND,
                            parentDefinition,
                            definition.id(),
                            expiresAt,
                            enabled));
        }

        private PipelineGrant grant(
                UUID tenantId,
                UUID counterpartyTenantId,
                PipelineGrant.Direction direction,
                UUID upstreamDefinitionId,
                UUID downstreamDefinitionId,
                Instant expiresAt) {
            return grant(
                    tenantId,
                    counterpartyTenantId,
                    direction,
                    upstreamDefinitionId,
                    downstreamDefinitionId,
                    expiresAt,
                    true);
        }

        private PipelineGrant grant(
                UUID tenantId,
                UUID counterpartyTenantId,
                PipelineGrant.Direction direction,
                UUID upstreamDefinitionId,
                UUID downstreamDefinitionId,
                Instant expiresAt,
                boolean enabled) {
            return new PipelineGrant(
                    grantId,
                    tenantId,
                    direction,
                    counterpartyTenantId,
                    upstreamDefinitionId,
                    downstreamDefinitionId,
                    Set.of(PipelineGrant.Scope.CALL),
                    enabled,
                    expiresAt,
                    "owner",
                    "approver",
                    NOW,
                    NOW);
        }

        private static String grantKey(UUID tenantId, UUID grantId) {
            return tenantId + ":" + grantId;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }
}
