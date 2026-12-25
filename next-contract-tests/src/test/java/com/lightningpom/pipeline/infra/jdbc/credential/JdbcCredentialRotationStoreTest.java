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
package com.lightningpom.pipeline.infra.jdbc.credential;

import static com.lightningpom.core.credential.CredentialRotationStore.VersionCounts;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.identity.infra.jdbc.credential.JdbcCredentialRotationStore;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildConfigStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildHookStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcGitRepositoryStore;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The rotation store reads the six tables as one surface and replaces one row's ciphertext by table. */
class JdbcCredentialRotationStoreTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");

    @Test
    void countsByVersionAndReplaceFollowTheRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation.db"))) {
            JdbcCredentialRotationStore store = new JdbcCredentialRotationStore(fixture.jdbc());
            UUID asset = UUID.randomUUID();
            UUID registry = UUID.randomUUID();
            UUID repository = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO asset (tenant_id, id, name, host, port, username, auth_type,"
                                    + " secret_ciphertext, key_version, created_at_epoch_millis, created_by,"
                                    + " updated_at_epoch_millis, updated_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            asset.toString(),
                            "edge",
                            "127.0.0.1",
                            22,
                            "root",
                            "PASSWORD",
                            "v1:AAAA",
                            1,
                            NOW.toEpochMilli(),
                            "operator",
                            NOW.toEpochMilli(),
                            "operator");
            fixture.jdbc()
                    .update(
                            "INSERT INTO docker_registry (tenant_id, id, host, username, secret_ciphertext,"
                                    + " key_version, created_by, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            registry.toString(),
                            "registry.example",
                            "user",
                            "v1:BBBB",
                            1,
                            "operator",
                            NOW.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO git_repository (tenant_id, id, url, username, secret_ciphertext,"
                                    + " key_version, created_by, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            repository.toString(),
                            "https://git.example/repo",
                            "user",
                            "v2:CCCC",
                            2,
                            "operator",
                            NOW.toEpochMilli());

            assertEquals(
                    new VersionCounts(1, 1, 0, 0, 0, 0, 0),
                    store.countsByVersion().get(1),
                    "the first version has one asset and one registry row");
            assertEquals(
                    new VersionCounts(0, 0, 1, 0, 0, 0, 0),
                    store.countsByVersion().get(2));

            store.replace(CredentialRotationStore.ASSET, TENANT, asset.toString(), "v2:DDDD", 2);

            assertEquals(
                    new VersionCounts(0, 1, 0, 0, 0, 0, 0),
                    store.countsByVersion().get(1));
            assertEquals(
                    new VersionCounts(1, 0, 1, 0, 0, 0, 0),
                    store.countsByVersion().get(2));
            List<CredentialRotationStore.SecretRow> rows = store.secretRows();
            assertTrue(rows.stream()
                    .anyMatch(row -> row.table().equals(CredentialRotationStore.ASSET)
                            && row.ciphertext().equals("v2:DDDD")
                            && row.keyVersion() == 2));
        }
    }

    @Test
    void everyCredentialTableCanBeReplacedAndAnUnknownNameIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation.db"))) {
            JdbcCredentialRotationStore store = new JdbcCredentialRotationStore(fixture.jdbc());
            UUID registry = UUID.randomUUID();
            UUID repository = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO docker_registry (tenant_id, id, host, username, secret_ciphertext,"
                                    + " key_version, created_by, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            registry.toString(),
                            "registry.example",
                            "user",
                            "v1:BBBB",
                            1,
                            "operator",
                            NOW.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO git_repository (tenant_id, id, url, username, secret_ciphertext,"
                                    + " key_version, created_by, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            repository.toString(),
                            "https://git.example/repo",
                            "user",
                            "v1:CCCC",
                            1,
                            "operator",
                            NOW.toEpochMilli());

            store.replace(CredentialRotationStore.DOCKER_REGISTRY, TENANT, registry.toString(), "v2:EEEE", 2);
            store.replace(CredentialRotationStore.GIT_REPOSITORY, TENANT, repository.toString(), "v2:FFFF", 2);

            assertEquals(
                    new VersionCounts(0, 1, 1, 0, 0, 0, 0),
                    store.countsByVersion().get(2));
            assertFalse(store.countsByVersion().containsKey(1), "both rows moved, so version 1 has no count");
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.replace("credential_typo", TENANT, registry.toString(), "v2:0000", 2));
        }
    }

    /** An SVN row carries its envelope in different columns; its GIT sibling in the same table must be untouched. */
    @Test
    void anSvnRepositoryRowRotatesThroughItsOwnColumns(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation.db"))) {
            JdbcCredentialRotationStore store = new JdbcCredentialRotationStore(fixture.jdbc());
            UUID git = UUID.randomUUID();
            UUID svn = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO git_repository (tenant_id, id, kind, url, username, secret_ciphertext,"
                                    + " key_version, created_by, created_at_epoch_millis)"
                                    + " VALUES (?, ?, 'GIT', ?, ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            git.toString(),
                            "https://git.example/repo",
                            "user",
                            "git-v1",
                            1,
                            "operator",
                            NOW.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO git_repository (tenant_id, id, kind, svn_url, svn_username,"
                                    + " svn_secret_ciphertext, svn_key_version, created_by, created_at_epoch_millis)"
                                    + " VALUES (?, ?, 'SVN', ?, ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            svn.toString(),
                            "svn://svn.example/repo",
                            "user",
                            "svn-v1",
                            1,
                            "operator",
                            NOW.toEpochMilli());

            assertEquals(
                    new VersionCounts(0, 0, 2, 0, 0, 0, 0),
                    store.countsByVersion().get(1),
                    "both shapes live in git_repository and both name version 1");
            List<CredentialRotationStore.SecretRow> rows = store.secretRows();
            assertTrue(rows.stream()
                    .anyMatch(row -> row.table().equals(CredentialRotationStore.GIT_REPOSITORY)
                            && row.handle().equals(git.toString())
                            && row.ciphertext().equals("git-v1")));
            assertTrue(rows.stream()
                    .anyMatch(row -> row.table().equals(CredentialRotationStore.GIT_REPOSITORY_SVN)
                            && row.handle().equals(svn.toString())
                            && row.ciphertext().equals("svn-v1")
                            && row.keyVersion() == 1));

            store.replace(CredentialRotationStore.GIT_REPOSITORY_SVN, TENANT, svn.toString(), "svn-v2", 2);

            assertEquals(
                    "svn-v2",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT svn_secret_ciphertext FROM git_repository WHERE id = ?",
                                    String.class,
                                    svn.toString()));
            assertEquals(
                    2,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT svn_key_version FROM git_repository WHERE id = ?",
                                    Integer.class,
                                    svn.toString()));
            assertEquals(
                    "git-v1",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT secret_ciphertext FROM git_repository WHERE id = ?",
                                    String.class,
                                    git.toString()));
            assertEquals(
                    new VersionCounts(0, 0, 1, 0, 0, 0, 0),
                    store.countsByVersion().get(1));
            assertEquals(
                    new VersionCounts(0, 0, 1, 0, 0, 0, 0),
                    store.countsByVersion().get(2));
        }
    }

    /** The trigger's version column is VARCHAR, and CRON triggers have no envelope at all. */
    @Test
    void aHookTriggerVersionIsReadAsANumberAndOnlySealedRowsAreSelected(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation.db"))) {
            JdbcCredentialRotationStore store = new JdbcCredentialRotationStore(fixture.jdbc());
            UUID definition = UUID.randomUUID();
            UUID hook = UUID.randomUUID();
            UUID cron = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO pipeline_definition (tenant_id, id, name, created_by,"
                                    + " created_at_epoch_millis, updated_by, updated_at_epoch_millis)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            definition.toString(),
                            "rotation",
                            "operator",
                            NOW.toEpochMilli(),
                            "operator",
                            NOW.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO pipeline_trigger (tenant_id, id, definition_id, kind, secret_ciphertext,"
                                    + " secret_key_version, created_at_epoch_millis, updated_at_epoch_millis)"
                                    + " VALUES (?, ?, ?, 'HOOK', ?, ?, ?, ?)",
                            TENANT.toString(),
                            hook.toString(),
                            definition.toString(),
                            "hook-v1",
                            "1",
                            NOW.toEpochMilli(),
                            NOW.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO pipeline_trigger (tenant_id, id, definition_id, kind, cron_expression,"
                                    + " timezone, next_fire_at_epoch_millis, created_at_epoch_millis,"
                                    + " updated_at_epoch_millis) VALUES (?, ?, ?, 'CRON', ?, ?, ?, ?, ?)",
                            TENANT.toString(),
                            cron.toString(),
                            definition.toString(),
                            "0 0 * * *",
                            "UTC",
                            NOW.toEpochMilli(),
                            NOW.toEpochMilli(),
                            NOW.toEpochMilli());

            assertEquals(
                    new VersionCounts(0, 0, 0, 0, 0, 0, 1),
                    store.countsByVersion().get(1),
                    "the VARCHAR version is counted as version 1, and the CRON trigger has no version");
            assertTrue(store.secretRows().stream()
                    .anyMatch(row -> row.table().equals(CredentialRotationStore.PIPELINE_TRIGGER)
                            && row.handle().equals(hook.toString())
                            && row.ciphertext().equals("hook-v1")
                            && row.keyVersion() == 1));
            assertFalse(store.secretRows().stream().anyMatch(row -> row.handle().equals(cron.toString())));

            store.replace(CredentialRotationStore.PIPELINE_TRIGGER, TENANT, hook.toString(), "hook-v2", 2);

            assertEquals(
                    "2",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT secret_key_version FROM pipeline_trigger WHERE id = ?",
                                    String.class,
                                    hook.toString()));
            assertEquals(
                    new VersionCounts(0, 0, 0, 0, 0, 0, 1),
                    store.countsByVersion().get(2));
        }
    }

    /**
     * The hook and channel tables joined the surface after the others, so their counts and replace statements
     * are measured here; the guard row is the lock itself, and a database without it refuses the rotation
     * instead of running unlocked.
     */
    @Test
    void hookAndChannelRowsRotateAndAMissingGuardRefusesTheLock(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation.db"))) {
            JdbcCredentialRotationStore store = new JdbcCredentialRotationStore(fixture.jdbc());
            UUID configId = seedHook(fixture);
            UUID channel = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO alert_channel (tenant_id, id, name, kind, provider, endpoint_hint,"
                                    + " config_ciphertext, key_version, enabled, created_by, created_at_epoch_millis,"
                                    + " updated_by, updated_at_epoch_millis)"
                                    + " VALUES (?, ?, ?, 'EMAIL', NULL, ?, ?, ?, 1, ?, ?, ?, ?)",
                            TENANT.toString(),
                            channel.toString(),
                            "ops-mail",
                            "ops@lightningpom.local",
                            "v1:IIII",
                            1,
                            "operator",
                            NOW.toEpochMilli(),
                            "operator",
                            NOW.toEpochMilli());

            assertEquals(
                    new VersionCounts(0, 0, 1, 1, 1, 0, 0),
                    store.countsByVersion().get(1),
                    "the hook's repository, the hook and the channel each contribute their own count");

            store.replace(CredentialRotationStore.BUILD_HOOK, TENANT, configId.toString(), "hook-v2", 2);
            store.replace(CredentialRotationStore.ALERT_CHANNEL, TENANT, channel.toString(), "v2:JJJJ", 2);

            assertEquals(
                    "hook-v2",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT secret_ciphertext FROM build_hook WHERE config_id = ?",
                                    String.class,
                                    configId.toString()));
            assertEquals(
                    "v2:JJJJ",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT config_ciphertext FROM alert_channel WHERE id = ?",
                                    String.class,
                                    channel.toString()));
            assertEquals(
                    new VersionCounts(0, 0, 1, 0, 0, 0, 0),
                    store.countsByVersion().get(1),
                    "the hook and the channel moved, leaving only their repository at version 1");

            fixture.jdbc().update("DELETE FROM credential_rotation_guard WHERE id = 1");
            assertThrows(IllegalStateException.class, store::lock, "without the guard row the rotation must not run");
        }
    }

    /** A trigger version the codec cannot read is refused rather than silently counted as zero. */
    @Test
    void aTriggerVersionThatIsNotANumberIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation.db"))) {
            JdbcCredentialRotationStore store = new JdbcCredentialRotationStore(fixture.jdbc());
            insertTrigger(fixture, "bad-version", "two");

            IllegalStateException malformed = assertThrows(IllegalStateException.class, store::countsByVersion);
            assertTrue(malformed.getMessage().contains("malformed"));
        }
    }

    private static void insertTrigger(SqliteFixture fixture, String id, String version) {
        UUID definition = UUID.randomUUID();
        fixture.jdbc()
                .update(
                        "INSERT INTO pipeline_definition (tenant_id, id, name, created_by,"
                                + " created_at_epoch_millis, updated_by, updated_at_epoch_millis)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                        TENANT.toString(),
                        definition.toString(),
                        "rotation",
                        "operator",
                        NOW.toEpochMilli(),
                        "operator",
                        NOW.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT INTO pipeline_trigger (tenant_id, id, definition_id, kind, secret_ciphertext,"
                                + " secret_key_version, created_at_epoch_millis, updated_at_epoch_millis)"
                                + " VALUES (?, ?, ?, 'HOOK', ?, ?, ?, ?)",
                        TENANT.toString(),
                        id,
                        definition.toString(),
                        "hook-v1",
                        version,
                        NOW.toEpochMilli(),
                        NOW.toEpochMilli());
    }

    private static UUID seedHook(SqliteFixture fixture) {
        JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
        UUID repositoryId = UUID.randomUUID();
        repositories.create(new GitRepository(
                repositoryId,
                TENANT,
                "https://git.example.com/team/app.git",
                "ops",
                new SealedSecret("sealed-cred", 1),
                "owner-1",
                NOW));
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
                NOW,
                "owner-1",
                NOW,
                "owner-1");
        configs.create(config);
        new JdbcBuildHookStore(fixture.jdbc())
                .save(new BuildHook(TENANT, config.id(), new SealedSecret("hook-v1", 1), NOW, "owner-1"));
        return config.id();
    }

    /**
     * The sixth table is addressed by name, and only its sealed rows are in scope: a plaintext variable has no
     * ciphertext to re-seal, so a rotation that picked it up would rewrite a row into a shape the CHECK forbids.
     */
    @Test
    void aSealedTenantVariableIsAddressedByItsNameAndAPlainOneIsLeftAlone(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation.db"))) {
            JdbcCredentialRotationStore store = new JdbcCredentialRotationStore(fixture.jdbc());
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_variable (tenant_id, var_key, plain_value, sealed_value, key_version,"
                                    + " is_secret, created_at_epoch_millis, created_by, updated_at_epoch_millis,"
                                    + " updated_by) VALUES (?, ?, NULL, ?, ?, 1, ?, ?, ?, ?)",
                            TENANT.toString(),
                            "DB_PASSWORD",
                            "v1:GGGG",
                            1,
                            NOW.toEpochMilli(),
                            "owner",
                            NOW.toEpochMilli(),
                            "owner");
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_variable (tenant_id, var_key, plain_value, sealed_value, key_version,"
                                    + " is_secret, created_at_epoch_millis, created_by, updated_at_epoch_millis,"
                                    + " updated_by) VALUES (?, ?, ?, NULL, NULL, 0, ?, ?, ?, ?)",
                            TENANT.toString(),
                            "REGION",
                            "eu-west",
                            NOW.toEpochMilli(),
                            "owner",
                            NOW.toEpochMilli(),
                            "owner");

            assertEquals(
                    new VersionCounts(0, 0, 0, 0, 0, 1, 0),
                    store.countsByVersion().get(1),
                    "only the sealed variable names a version; the plaintext one has nothing to rotate");
            List<CredentialRotationStore.SecretRow> before = store.secretRows();
            assertTrue(
                    before.stream()
                            .anyMatch(row -> row.table().equals(CredentialRotationStore.TENANT_VARIABLE)
                                    && row.handle().equals("DB_PASSWORD")
                                    && row.ciphertext().equals("v1:GGGG")),
                    "the variable name is the handle, so the use case can hand it back to replace()");
            assertFalse(
                    before.stream().anyMatch(row -> row.handle().equals("REGION")),
                    "a plaintext variable is not a rotation row");

            store.replace(CredentialRotationStore.TENANT_VARIABLE, TENANT, "DB_PASSWORD", "v2:HHHH", 2);

            assertEquals(
                    new VersionCounts(0, 0, 0, 0, 0, 1, 0),
                    store.countsByVersion().get(2));
            assertFalse(store.countsByVersion().containsKey(1), "the sealed row moved, and it was the only one at 1");
            assertTrue(
                    store.secretRows().stream()
                            .anyMatch(row -> row.handle().equals("DB_PASSWORD")
                                    && row.ciphertext().equals("v2:HHHH")
                                    && row.keyVersion() == 2),
                    "replace() reaches the row by (tenant, name) and writes only the envelope columns");
            assertEquals(
                    "eu-west",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT plain_value FROM tenant_variable WHERE var_key = ?",
                                    String.class,
                                    "REGION"),
                    "the plaintext row is untouched");
        }
    }
}
