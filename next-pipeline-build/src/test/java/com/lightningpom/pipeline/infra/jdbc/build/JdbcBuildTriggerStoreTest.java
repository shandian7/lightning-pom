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
package com.lightningpom.pipeline.infra.jdbc.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildTrigger;
import com.lightningpom.pipeline.core.build.BuildTriggerNameTakenException;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The bearer-token build trigger rows (P2#17). The interesting claims are the two unique indexes (a token hash
 * is an address across tenants; a name is unique per config) and the claim statement, which decides revoked,
 * expired and the row's own interval in one update.
 */
class JdbcBuildTriggerStoreTest {

    private static final Instant NOW = Instant.parse("2026-11-22T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID CONFIG = UUID.randomUUID();
    /** The column carries a CHECK on 64 characters: a digest, never a short stand-in. */
    private static final String HASH_A = "a".repeat(64);

    private static final String HASH_B = "b".repeat(64);

    @Test
    void aTriggerRoundTripsAndIsFoundByItsTokenHash(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            seedConfig(fixture.jdbc(), TENANT, CONFIG);
            BuildTrigger trigger = trigger("ci", HASH_A, NOW.plusSeconds(3600), 60);
            store.create(trigger);

            Optional<BuildTrigger> found = store.findByTokenHash(HASH_A);
            assertTrue(found.isPresent());
            assertEquals("ci", found.get().name());
            assertEquals(60, found.get().minIntervalSeconds());
            assertEquals(1, store.list(TENANT, CONFIG).size());
        }
    }

    @Test
    void aSecondRowWithTheSameTokenHashIsRefusedAcrossTenants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            seedConfig(fixture.jdbc(), TENANT, CONFIG);
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 60));
            TenantId otherTenant = new TenantId(UUID.randomUUID());
            UUID otherConfig = UUID.randomUUID();
            seedConfig(fixture.jdbc(), otherTenant, otherConfig);
            BuildTrigger clash = new BuildTrigger(
                    UUID.randomUUID(),
                    otherTenant,
                    otherConfig,
                    "other",
                    HASH_A,
                    "bt_aaaaaa",
                    60,
                    NOW.plusSeconds(3600),
                    null,
                    null,
                    NOW,
                    "someone");
            // The digest is the address of the public door, so a duplicate would make one token reach two rows.
            assertThrows(BuildTriggerNameTakenException.class, () -> store.create(clash));
        }
    }

    @Test
    void aNameIsUniquePerConfig(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            seedConfig(fixture.jdbc(), TENANT, CONFIG);
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 60));
            assertThrows(
                    BuildTriggerNameTakenException.class,
                    () -> store.create(trigger("ci", HASH_B, NOW.plusSeconds(3600), 60)));
        }
    }

    @Test
    void claimSpendsTheIntervalOnce(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            seedConfig(fixture.jdbc(), TENANT, CONFIG);
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 60));

            assertTrue(store.claim(HASH_A, NOW), "the first use spends the window");
            assertFalse(store.claim(HASH_A, NOW.plusSeconds(30)), "inside the interval is refused");
            assertTrue(store.claim(HASH_A, NOW.plusSeconds(61)), "past the interval is allowed again");
        }
    }

    @Test
    void aRevokedOrExpiredRowCannotBeClaimed(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            seedConfig(fixture.jdbc(), TENANT, CONFIG);
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 0));
            store.revoke(TENANT, CONFIG, store.list(TENANT, CONFIG).getFirst().id(), NOW.plusSeconds(10));
            assertFalse(store.claim(HASH_A, NOW.plusSeconds(20)), "a revoked door stays closed");

            store.create(trigger("expiring", HASH_B, NOW.plusSeconds(30), 0));
            assertFalse(store.claim(HASH_B, NOW.plusSeconds(31)), "an expired door stays closed");
        }
    }

    @Test
    void deletingTheConfigurationRemovesItsTriggers(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            seedConfig(fixture.jdbc(), TENANT, CONFIG);
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 60));
            assertEquals(1, store.list(TENANT, CONFIG).size());

            fixture.jdbc()
                    .update(
                            "DELETE FROM build_config WHERE tenant_id = ? AND id = ?",
                            TENANT.toString(),
                            CONFIG.toString());

            assertTrue(store.findByTokenHash(HASH_A).isEmpty(), "a trigger must not outlive its configuration");
            assertEquals(0, store.list(TENANT, CONFIG).size());
        }
    }

    private static void seedConfig(JdbcTemplate jdbc, TenantId tenant, UUID configId) {
        UUID repository = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO git_repository (tenant_id, id, kind, url, username, secret_ciphertext, key_version,"
                        + " created_by, created_at_epoch_millis)"
                        + " VALUES (?, ?, 'GIT', ?, 'git', 'sealed', 1, 'tests', 0)",
                tenant.toString(),
                repository.toString(),
                "https://git.example/" + repository);
        jdbc.update(
                "INSERT INTO build_config (tenant_id, id, name, repository_id, branch, build_command, artifact_paths,"
                        + " retention_days, created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by)"
                        + " VALUES (?, ?, ?, ?, 'main', './build.sh', 'dist/app.jar', 7, 0, 'tests', 0, 'tests')",
                tenant.toString(),
                configId.toString(),
                "config-" + configId,
                repository.toString());
    }

    private static BuildTrigger trigger(String name, String hash, Instant expiresAt, int minIntervalSeconds) {
        return new BuildTrigger(
                UUID.randomUUID(),
                TENANT,
                CONFIG,
                name,
                hash,
                hash.substring(0, Math.min(8, hash.length())),
                minIntervalSeconds,
                expiresAt,
                null,
                null,
                NOW,
                "operator");
    }
}
