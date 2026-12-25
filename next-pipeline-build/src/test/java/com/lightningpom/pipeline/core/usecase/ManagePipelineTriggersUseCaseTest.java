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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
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

class ManagePipelineTriggersUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
    private static final Principal OWNER = new Principal("owner", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("observer", TENANT, Set.of(Role.OBSERVER));

    @Test
    void cronAndHookConfigurationAreAuditedAndSecretsAreReturnedOnlyWhenCreatedOrRotated() {
        TriggerStore store = new TriggerStore();
        List<String> actions = new ArrayList<>();
        AuditRecorder audit = audit(actions);
        PipelineDefinition definition = definition();
        PipelineStore definitions = proxy(PipelineStore.class, (proxy, method, args) -> {
            if (method.getName().equals("findDefinition")) {
                return Optional.of(definition);
            }
            throw new UnsupportedOperationException(method.getName());
        });
        BuildHookCipher cipher = proxy(BuildHookCipher.class, (proxy, method, args) -> {
            if (method.getName().equals("seal")) {
                return new SealedSecret("sealed:" + args[0], 1);
            }
            if (method.getName().equals("open")) {
                return ((SealedSecret) args[0]).ciphertext().substring("sealed:".length());
            }
            throw new UnsupportedOperationException(method.getName());
        });
        ManagePipelineTriggersUseCase triggers =
                new ManagePipelineTriggersUseCase(store, definitions, cipher, audit, NoTransactionUnitOfWork.INSTANCE);

        var cron = triggers.cron(OWNER, TENANT, definition.id(), "0 0 * * *", "UTC", true, 30, NOW);
        assertEquals(PipelineTriggerKind.CRON, cron.trigger().kind());
        assertEquals("UTC", cron.trigger().timezone());
        assertNotNull(cron.trigger().nextFireAt());
        assertNull(cron.secret());
        assertEquals(
                PipelineTriggerKind.CRON,
                triggers.cron(OWNER, TENANT, definition.id(), "0 6 * * *", "Asia/Shanghai", false, 60, NOW)
                        .trigger()
                        .kind());

        var firstHook = triggers.hook(OWNER, TENANT, definition.id(), true, 10, NOW);
        assertNotNull(firstHook.secret());
        var secondHook = triggers.hook(OWNER, TENANT, definition.id(), false, 20, NOW.plusSeconds(1));
        assertNull(secondHook.secret());
        var rotated = triggers.rotateHook(OWNER, TENANT, definition.id(), NOW.plusSeconds(2));
        assertNotNull(rotated.secret());
        assertNotEquals(firstHook.secret(), rotated.secret());
        assertEquals(2, triggers.view(OWNER, TENANT, definition.id()).size());
        assertEquals(
                List.of(
                        "pipeline.trigger.create",
                        "pipeline.trigger.update",
                        "pipeline.trigger.create",
                        "pipeline.trigger.update",
                        "pipeline.trigger.update"),
                actions);

        triggers.delete(OWNER, TENANT, definition.id(), PipelineTriggerKind.CRON, NOW.plusSeconds(3));
        assertEquals(1, triggers.view(OWNER, TENANT, definition.id()).size());
        assertEquals("pipeline.trigger.delete", actions.getLast());
    }

    @Test
    void invalidConfigurationMissingDefinitionsAndUnauthorizedCallersAreRefused() {
        TriggerStore store = new TriggerStore();
        PipelineDefinition definition = definition();
        PipelineStore definitions = proxy(PipelineStore.class, (proxy, method, args) -> {
            if (method.getName().equals("findDefinition")) {
                return args[1].equals(definition.id()) ? Optional.of(definition) : Optional.empty();
            }
            throw new UnsupportedOperationException(method.getName());
        });
        BuildHookCipher cipher = proxy(BuildHookCipher.class, (proxy, method, args) -> new SealedSecret("sealed", 1));
        ManagePipelineTriggersUseCase triggers = new ManagePipelineTriggersUseCase(
                store, definitions, cipher, audit(new ArrayList<>()), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                StageRefInvalidException.class,
                () -> triggers.cron(OWNER, TENANT, definition.id(), "0 0 * * *", "Not/AZone", true, 0, NOW));
        assertThrows(
                StageRefInvalidException.class,
                () -> triggers.cron(OWNER, TENANT, definition.id(), "not cron", "UTC", true, 0, NOW));
        assertThrows(
                StageRefInvalidException.class, () -> triggers.hook(OWNER, TENANT, definition.id(), true, 86401, NOW));
        assertThrows(
                PipelineNotFoundException.class, () -> triggers.hook(OWNER, TENANT, UUID.randomUUID(), true, 0, NOW));
        assertThrows(PipelineNotFoundException.class, () -> triggers.rotateHook(OWNER, TENANT, definition.id(), NOW));
        assertThrows(AuthorizationException.class, () -> triggers.view(OBSERVER, TENANT, definition.id()));
        assertTrue(store.rows.values().stream().allMatch(List::isEmpty));
    }

    private static PipelineDefinition definition() {
        return new PipelineDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                "pipeline",
                "",
                true,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                List.of());
    }

    private static AuditRecorder audit(List<String> actions) {
        return proxy(AuditRecorder.class, (proxy, method, args) -> {
            if (method.getName().equals("append")) {
                actions.add(((AuditEvent) args[0]).action());
            }
            return null;
        });
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static final class TriggerStore implements PipelineTriggerStore {
        private final Map<UUID, List<PipelineTrigger>> rows = new HashMap<>();

        private List<PipelineTrigger> mutableTriggers(UUID tenantId, UUID definitionId) {
            return rows.computeIfAbsent(definitionId, _ -> new ArrayList<>());
        }

        @Override
        public Optional<PipelineTrigger> findHook(UUID hookId) {
            return findHookRow(hookId);
        }

        private Optional<PipelineTrigger> findHookRow(UUID hookId) {
            return rows.values().stream()
                    .flatMap(List::stream)
                    .filter(row ->
                            row.kind() == PipelineTriggerKind.HOOK && row.id().equals(hookId))
                    .findFirst();
        }

        @Override
        public List<PipelineTrigger> triggers(UUID tenantId, UUID definitionId) {
            return List.copyOf(mutableTriggers(tenantId, definitionId));
        }

        @Override
        public Optional<PipelineTrigger> find(UUID tenantId, UUID triggerId) {
            return rows.values().stream()
                    .flatMap(List::stream)
                    .filter(row -> row.tenantId().equals(tenantId) && row.id().equals(triggerId))
                    .findFirst();
        }

        @Override
        public boolean updateCron(
                UUID tenantId,
                UUID triggerId,
                String cronExpression,
                String timezone,
                boolean enabled,
                Instant nextFireAt,
                Instant expectedUpdatedAt,
                Instant now) {
            for (List<PipelineTrigger> list : rows.values()) {
                for (int i = 0; i < list.size(); i++) {
                    PipelineTrigger row = list.get(i);
                    if (row.id().equals(triggerId)
                            && row.kind() == PipelineTriggerKind.CRON
                            && row.updatedAt().toEpochMilli() == expectedUpdatedAt.toEpochMilli()) {
                        list.set(
                                i,
                                new PipelineTrigger(
                                        row.id(),
                                        row.tenantId(),
                                        row.definitionId(),
                                        row.kind(),
                                        cronExpression,
                                        timezone,
                                        row.secret(),
                                        enabled,
                                        nextFireAt,
                                        row.lastFiredAt(),
                                        row.lastMissedAt(),
                                        row.minIntervalSeconds(),
                                        null,
                                        null,
                                        row.createdAt(),
                                        now));
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public boolean updateHookEnabled(
                UUID tenantId, UUID triggerId, boolean enabled, Instant expectedUpdatedAt, Instant now) {
            for (List<PipelineTrigger> list : rows.values()) {
                for (int i = 0; i < list.size(); i++) {
                    PipelineTrigger row = list.get(i);
                    if (row.id().equals(triggerId)
                            && row.kind() == PipelineTriggerKind.HOOK
                            && row.updatedAt().toEpochMilli() == expectedUpdatedAt.toEpochMilli()) {
                        list.set(
                                i,
                                new PipelineTrigger(
                                        row.id(),
                                        row.tenantId(),
                                        row.definitionId(),
                                        row.kind(),
                                        row.cronExpression(),
                                        row.timezone(),
                                        row.secret(),
                                        enabled,
                                        row.nextFireAt(),
                                        row.lastFiredAt(),
                                        row.lastMissedAt(),
                                        row.minIntervalSeconds(),
                                        row.claimToken(),
                                        row.claimExpiresAt(),
                                        row.createdAt(),
                                        now));
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public boolean deleteById(UUID tenantId, UUID triggerId) {
            for (List<PipelineTrigger> list : rows.values()) {
                if (list.removeIf(
                        row -> row.tenantId().equals(tenantId) && row.id().equals(triggerId))) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void upsertCron(
                UUID tenantId,
                UUID definitionId,
                String cronExpression,
                String timezone,
                boolean enabled,
                int minIntervalSeconds,
                Instant nextFireAt,
                Instant now) {
            upsert(new PipelineTrigger(
                    UUID.randomUUID(),
                    tenantId,
                    definitionId,
                    PipelineTriggerKind.CRON,
                    cronExpression,
                    timezone,
                    null,
                    enabled,
                    nextFireAt,
                    null,
                    null,
                    minIntervalSeconds,
                    null,
                    null,
                    now,
                    now));
        }

        @Override
        public void upsertHook(
                UUID tenantId,
                UUID definitionId,
                boolean enabled,
                int minIntervalSeconds,
                SealedSecret secret,
                Instant now) {
            PipelineTrigger existing = mutableTriggers(tenantId, definitionId).stream()
                    .filter(row -> row.kind() == PipelineTriggerKind.HOOK)
                    .findFirst()
                    .orElse(null);
            upsert(new PipelineTrigger(
                    existing == null ? UUID.randomUUID() : existing.id(),
                    tenantId,
                    definitionId,
                    PipelineTriggerKind.HOOK,
                    null,
                    null,
                    secret == null ? existing.secret() : secret,
                    enabled,
                    null,
                    null,
                    null,
                    minIntervalSeconds,
                    null,
                    null,
                    existing == null ? now : existing.createdAt(),
                    now));
        }

        private void upsert(PipelineTrigger trigger) {
            List<PipelineTrigger> list = mutableTriggers(trigger.tenantId(), trigger.definitionId());
            list.removeIf(row -> row.kind() == trigger.kind());
            list.add(trigger);
        }

        @Override
        public boolean rotateHookSecret(UUID tenantId, UUID triggerId, SealedSecret secret, Instant now) {
            for (List<PipelineTrigger> list : rows.values()) {
                for (int i = 0; i < list.size(); i++) {
                    PipelineTrigger row = list.get(i);
                    if (row.id().equals(triggerId)) {
                        list.set(
                                i,
                                new PipelineTrigger(
                                        row.id(),
                                        row.tenantId(),
                                        row.definitionId(),
                                        row.kind(),
                                        row.cronExpression(),
                                        row.timezone(),
                                        secret,
                                        row.enabled(),
                                        row.nextFireAt(),
                                        row.lastFiredAt(),
                                        row.lastMissedAt(),
                                        row.minIntervalSeconds(),
                                        row.claimToken(),
                                        row.claimExpiresAt(),
                                        row.createdAt(),
                                        now));
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public boolean delete(UUID tenantId, UUID definitionId, PipelineTriggerKind kind) {
            return mutableTriggers(tenantId, definitionId).removeIf(row -> row.kind() == kind);
        }

        @Override
        public List<PipelineTrigger> dueCron(Instant now, int limit) {
            return List.of();
        }

        @Override
        public boolean claimCron(
                UUID tenantId,
                UUID triggerId,
                Instant expectedFireAt,
                Instant now,
                Instant leaseUntil,
                String claimToken) {
            return false;
        }

        @Override
        public boolean completeCron(
                UUID tenantId,
                UUID triggerId,
                Instant expectedFireAt,
                String claimToken,
                Instant nextFireAt,
                Instant lastFiredAt,
                Instant lastMissedAt,
                Instant now) {
            return false;
        }

        @Override
        public boolean claimHook(UUID tenantId, UUID triggerId, Instant now, int minIntervalSeconds) {
            return true;
        }

        @Override
        public boolean reserveHookRequest(
                UUID tenantId,
                UUID triggerId,
                String idempotencyKey,
                long timestampSeconds,
                String bodySha256,
                Instant now) {
            return true;
        }

        @Override
        public void releaseHookRequest(UUID tenantId, UUID triggerId, String idempotencyKey) {}

        @Override
        public int cleanupHookRequests(Instant before) {
            return 0;
        }
    }
}
