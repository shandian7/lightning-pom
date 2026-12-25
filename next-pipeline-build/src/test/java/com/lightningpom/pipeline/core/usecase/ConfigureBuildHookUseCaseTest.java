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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The operator's side of the door: only an entitled operator may set or clear, the secret is sealed before
 * the row is written, and the audit event names the configuration but never the secret.
 */
class ConfigureBuildHookUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));
    private static final UUID CONFIG = UUID.randomUUID();

    private final Configs configs = new Configs();
    private final Hooks hooks = new Hooks();
    private final Cipher cipher = new Cipher();
    private final RecordingAudit audit = new RecordingAudit();
    private final ConfigureBuildHookUseCase useCase =
            new ConfigureBuildHookUseCase(configs, hooks, cipher, audit, NoTransactionUnitOfWork.INSTANCE);

    @Test
    void settingSealsTheSecretAndAuditsTheConfigurationOnly() {
        useCase.set(OWNER, TENANT, CONFIG, "0123456789abcdef", NOW);

        BuildHook row = hooks.rows.getFirst();
        assertEquals("sealed:0123456789abcdef", row.secret().ciphertext(), "what is stored is the envelope");
        assertEquals(OWNER.id(), row.updatedBy());
        assertEquals(ConfigureBuildHookUseCase.SET_VERB, audit.events.getFirst().action());
        assertFalse(
                audit.events.getFirst().detail().contains("0123456789abcdef"),
                "the secret must not travel into the chain");
        assertTrue(audit.events.getFirst().detail().contains("widget-main"), "the detail names the configuration");
    }

    @Test
    void aSecondSetRotatesTheOneRowRatherThanAddingADoor() {
        useCase.set(OWNER, TENANT, CONFIG, "first-secret-000000", NOW);
        useCase.set(OWNER, TENANT, CONFIG, "second-secret-00000", NOW);

        assertEquals(1, hooks.rows.size());
        assertEquals(
                "sealed:second-secret-00000", hooks.rows.getFirst().secret().ciphertext());
    }

    @Test
    void clearingRemovesTheDoorAndSaysSo() {
        useCase.set(OWNER, TENANT, CONFIG, "0123456789abcdef", NOW);
        useCase.clear(OWNER, TENANT, CONFIG, NOW);

        assertTrue(hooks.rows.isEmpty());
        assertEquals(ConfigureBuildHookUseCase.CLEAR_VERB, audit.events.get(1).action());
    }

    @Test
    void aShortSecretOrAnObserverIsRefusedBeforeAnyRowOrEvent() {
        assertThrows(IllegalArgumentException.class, () -> useCase.set(OWNER, TENANT, CONFIG, "short", NOW));
        assertThrows(
                AuthorizationException.class, () -> useCase.set(OBSERVER, TENANT, CONFIG, "0123456789abcdef", NOW));
        assertThrows(AuthorizationException.class, () -> useCase.clear(OBSERVER, TENANT, CONFIG, NOW));
        assertTrue(hooks.rows.isEmpty());
        assertTrue(audit.events.isEmpty());
    }

    private static final class Configs implements BuildConfigStore {

        private final BuildConfig row = new BuildConfig(
                CONFIG,
                TENANT,
                "widget-main",
                UUID.randomUUID(),
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                NOW,
                OWNER.id(),
                NOW,
                OWNER.id());

        @Override
        public void create(BuildConfig config) {}

        @Override
        public Optional<BuildConfig> findById(UUID id) {
            return id.equals(CONFIG) ? Optional.of(row) : Optional.empty();
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return id.equals(CONFIG) ? Optional.of(row) : Optional.empty();
        }

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.of(row);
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
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            return true;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return true;
        }
    }

    private static final class Hooks implements BuildHookStore {

        private final List<BuildHook> rows = new ArrayList<>();

        @Override
        public Optional<BuildHook> find(TenantId tenant, UUID configId) {
            return rows.stream().filter(row -> row.configId().equals(configId)).findFirst();
        }

        @Override
        public void save(BuildHook hook) {
            rows.removeIf(row -> row.configId().equals(hook.configId()));
            rows.add(hook);
        }

        @Override
        public boolean delete(TenantId tenant, UUID configId) {
            boolean removed = rows.removeIf(row -> row.configId().equals(configId));
            return removed;
        }

        @Override
        public boolean reserveRequest(
                TenantId tenant,
                UUID configId,
                String idempotencyKey,
                long timestampSeconds,
                String bodySha256,
                java.time.Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void releaseRequest(TenantId tenant, UUID configId, String idempotencyKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int cleanupRequests(java.time.Instant before) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class Cipher implements BuildHookCipher {

        @Override
        public SealedSecret seal(String secret) {
            return new SealedSecret("sealed:" + secret, 1);
        }

        @Override
        public String open(SealedSecret sealed) {
            return sealed.ciphertext().substring("sealed:".length());
        }
    }

    /** Inline transactions, as the other use-case units use. */
}
