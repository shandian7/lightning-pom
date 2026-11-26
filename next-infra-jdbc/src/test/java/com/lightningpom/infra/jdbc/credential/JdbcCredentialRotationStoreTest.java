package com.lightningpom.infra.jdbc.credential;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.credential.CredentialRotationStore.VersionCounts;
import com.lightningpom.infra.jdbc.SqliteFixture;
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
