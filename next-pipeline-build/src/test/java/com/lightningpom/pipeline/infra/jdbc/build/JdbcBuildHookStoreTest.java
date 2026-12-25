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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The hook row: set, rotate, clear, and the cascade that takes it with its configuration.
 *
 * <p>The cascade is the one that has to be measured rather than assumed: a hook for a configuration that is
 * gone would be a door whose id names nothing, and the engine is the only party that can refuse that.
 */
class JdbcBuildHookStoreTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.ofEpochMilli(1_700_000_000_000L);

    @Test
    void aHookRoundTripsRotatesAndClears(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("hooks.db"))) {
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
            JdbcBuildHookStore hooks = new JdbcBuildHookStore(fixture.jdbc());
            UUID configId = seedConfig(fixture);

            hooks.save(new BuildHook(TENANT, configId, new SealedSecret("sealed-one", 1), AT, "owner-1"));
            assertEquals(
                    "sealed-one",
                    hooks.find(TENANT, configId).orElseThrow().secret().ciphertext());

            hooks.save(new BuildHook(TENANT, configId, new SealedSecret("sealed-two", 2), AT, "owner-2"));
            BuildHook rotated = hooks.find(TENANT, configId).orElseThrow();
            assertEquals("sealed-two", rotated.secret().ciphertext(), "a rotation replaces the one secret");
            assertEquals(2, rotated.secret().keyVersion());
            assertEquals("owner-2", rotated.updatedBy());

            assertTrue(hooks.delete(TENANT, configId));
            assertTrue(hooks.find(TENANT, configId).isEmpty());
        }
    }

    /**
     * The claim is the primary key, so two instances presenting one delivery race on the insert and exactly
     * one wins. A released claim is free again: the sender whose build never started gets its retry treated
     * as the first attempt rather than as a replay.
     */
    @Test
    void aDeliveryIsClaimedOnceAndCanBeReleased(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("hooks.db"))) {
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
            JdbcBuildHookStore hooks = new JdbcBuildHookStore(fixture.jdbc());
            UUID configId = seedConfig(fixture);
            hooks.save(new BuildHook(TENANT, configId, new SealedSecret("sealed", 1), AT, "owner-1"));
            String key = "hook:" + "a".repeat(64);

            assertTrue(hooks.reserveRequest(TENANT, configId, key, AT.getEpochSecond(), "b".repeat(64), AT));
            assertFalse(
                    hooks.reserveRequest(TENANT, configId, key, AT.getEpochSecond(), "b".repeat(64), AT),
                    "the second presentation of one delivery loses the claim");

            hooks.releaseRequest(TENANT, configId, key);
            assertTrue(
                    hooks.reserveRequest(TENANT, configId, key, AT.getEpochSecond(), "b".repeat(64), AT),
                    "a released claim is free again, so the retry is the first attempt");
        }
    }

    @Test
    void claimsOlderThanTheWindowArePrunedAndOthersAreKept(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("hooks.db"))) {
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
            JdbcBuildHookStore hooks = new JdbcBuildHookStore(fixture.jdbc());
            UUID configId = seedConfig(fixture);
            hooks.save(new BuildHook(TENANT, configId, new SealedSecret("sealed", 1), AT, "owner-1"));
            hooks.reserveRequest(
                    TENANT,
                    configId,
                    "old",
                    AT.minusSeconds(3_600).getEpochSecond(),
                    "c".repeat(64),
                    AT.minusSeconds(3_600));
            hooks.reserveRequest(TENANT, configId, "fresh", AT.getEpochSecond(), "d".repeat(64), AT);

            assertEquals(1, hooks.cleanupRequests(AT.minusSeconds(600)));

            assertFalse(
                    hooks.reserveRequest(TENANT, configId, "fresh", AT.getEpochSecond(), "d".repeat(64), AT),
                    "a claim inside the window still defends its delivery");
            assertTrue(
                    hooks.reserveRequest(
                            TENANT, configId, "old", AT.minusSeconds(3_600).getEpochSecond(), "c".repeat(64), AT),
                    "a pruned claim no longer answers, which is why the window must outlive the signature");
        }
    }

    @Test
    void deletingTheConfigurationTakesItsHookWithIt(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("hooks.db"))) {
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
            JdbcBuildHookStore hooks = new JdbcBuildHookStore(fixture.jdbc());
            UUID configId = seedConfig(fixture);
            hooks.save(new BuildHook(TENANT, configId, new SealedSecret("sealed", 1), AT, "owner-1"));

            configs.delete(TENANT, configId);

            assertTrue(hooks.find(TENANT, configId).isEmpty(), "a door whose configuration is gone would name nothing");
        }
    }

    private static UUID seedConfig(SqliteFixture fixture) {
        JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
        UUID repositoryId = UUID.randomUUID();
        repositories.create(new GitRepository(
                repositoryId,
                TENANT,
                "https://git.example.com/team/app.git",
                "ops",
                new SealedSecret("sealed-cred", 1),
                "owner-1",
                AT));
        JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
        BuildConfig config = new BuildConfig(
                UUID.randomUUID(),
                TENANT,
                "widget-main",
                repositoryId,
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                AT,
                "owner-1",
                AT,
                "owner-1");
        configs.create(config);
        return config.id();
    }
}
