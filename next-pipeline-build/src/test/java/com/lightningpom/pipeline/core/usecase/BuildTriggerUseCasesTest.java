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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildTrigger;
import com.lightningpom.core.build.BuildTriggerStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildTriggerNameTakenException;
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
 * The console's half of the bearer-token build trigger (P2#17): the plaintext token exists once, the row keeps
 * only the digest, a trigger follows its config's row scope, and revocation is a timestamp.
 */
class BuildTriggerUseCasesTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-22T09:00:00Z");
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));
    private static final UUID CONFIG = UUID.randomUUID();

    private final Configs configs = new Configs();
    private final Triggers triggers = new Triggers();

    @Test
    void aCreatedTriggerReturnsTheTokenOnceAndStoresOnlyItsDigest() {
        var created = new CreateBuildTriggerUseCase(configs, triggers).create(OWNER, CONFIG, "ci", 30, 3600L, NOW);

        assertTrue(created.token().startsWith("bt_"));
        assertEquals(46, created.token().length());
        assertEquals(30, created.trigger().minIntervalSeconds());
        assertFalse(created.trigger().tokenHash().contains(created.token()), "the row never carries the plaintext");
        assertEquals(created.trigger().tokenHash(), triggers.rows.getFirst().tokenHash());
        assertEquals(BuildTrigger.TriggerState.ACTIVE, created.trigger().stateAt(NOW));
    }

    @Test
    void anObserverCannotCreateOrListTriggers() {
        assertThrows(
                AuthorizationException.class,
                () -> new CreateBuildTriggerUseCase(configs, triggers).create(OBSERVER, CONFIG, "ci", null, null, NOW));
        assertThrows(
                AuthorizationException.class,
                () -> new ListBuildTriggersUseCase(configs, triggers).list(OBSERVER, TENANT, CONFIG));
        assertThrows(
                AuthorizationException.class,
                () -> new RevokeBuildTriggerUseCase(configs, triggers)
                        .revoke(OBSERVER, TENANT, CONFIG, UUID.randomUUID(), NOW));
    }

    @Test
    void listingReturnsTheTriggersOfThatConfig() {
        CreateBuildTriggerUseCase create = new CreateBuildTriggerUseCase(configs, triggers);
        create.create(OWNER, CONFIG, "one", null, null, NOW);
        create.create(OWNER, CONFIG, "two", null, null, NOW);

        List<BuildTrigger> listed = new ListBuildTriggersUseCase(configs, triggers).list(OWNER, TENANT, CONFIG);
        assertEquals(2, listed.size());
    }

    @Test
    void revokingStampsTheRowInsteadOfDeletingIt() {
        var created = new CreateBuildTriggerUseCase(configs, triggers).create(OWNER, CONFIG, "ci", null, null, NOW);

        new RevokeBuildTriggerUseCase(configs, triggers)
                .revoke(OWNER, TENANT, CONFIG, created.trigger().id(), NOW.plusSeconds(60));

        BuildTrigger stored = triggers.rows.getFirst();
        assertNotNull(stored.revokedAt());
        assertEquals(BuildTrigger.TriggerState.REVOKED, stored.stateAt(NOW.plusSeconds(60)));
    }

    @Test
    void aNameClashIsRefusedByTheStore() {
        Triggers clashing = new Triggers();
        clashing.rejectNext = true;
        assertThrows(
                BuildTriggerNameTakenException.class,
                () -> new CreateBuildTriggerUseCase(configs, clashing).create(OWNER, CONFIG, "ci", null, null, NOW));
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

    private static final class Triggers implements BuildTriggerStore {

        private final List<BuildTrigger> rows = new ArrayList<>();
        private final Map<String, BuildTrigger> byHash = new LinkedHashMap<>();
        private boolean rejectNext;

        @Override
        public void create(BuildTrigger trigger) {
            if (rejectNext) {
                throw new BuildTriggerNameTakenException("taken: " + trigger.name());
            }
            rows.add(trigger);
            byHash.put(trigger.tokenHash(), trigger);
        }

        @Override
        public List<BuildTrigger> list(TenantId tenant, UUID configId) {
            return rows.stream().filter(row -> row.configId().equals(configId)).toList();
        }

        @Override
        public Optional<BuildTrigger> findByTokenHash(String tokenHash) {
            return Optional.ofNullable(byHash.get(tokenHash));
        }

        @Override
        public boolean revoke(TenantId tenant, UUID configId, UUID id, Instant revokedAt) {
            for (int index = 0; index < rows.size(); index++) {
                BuildTrigger row = rows.get(index);
                if (row.id().equals(id) && row.revokedAt() == null) {
                    BuildTrigger revoked = new BuildTrigger(
                            row.id(),
                            row.tenant(),
                            row.configId(),
                            row.name(),
                            row.tokenHash(),
                            row.tokenPrefix(),
                            row.minIntervalSeconds(),
                            row.expiresAt(),
                            revokedAt,
                            row.lastUsedAt(),
                            row.createdAt(),
                            row.createdBy());
                    rows.set(index, revoked);
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean claim(String tokenHash, Instant now) {
            return byHash.containsKey(tokenHash);
        }
    }
}
