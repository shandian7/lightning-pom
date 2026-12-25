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
package com.lightningpom.identity.infra.jdbc.credential;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.crypto.CredentialEnvelopes;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.credential.CredentialRotationStore.VersionCounts;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.RotateCredentialKeysUseCase;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The rotation pass commits rows and its audit line in one transaction.
 *
 * <p>The guard row, the row reads, every replace and the audit append share one local unit of work in
 * the service that owns the rotation store. A failure half-way through the pass must therefore leave
 * every row exactly as it was, including the rows already visited - that is the property a remote
 * store called over HTTP could not keep once each call committed on its own.
 */
class CredentialRotationTransactionTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private static final byte[] KEY_ONE = key((byte) 1);
    private static final byte[] KEY_TWO = key((byte) 2);

    private static final CredentialKeyring OLD_RING = new CredentialKeyring(Map.of(1, KEY_ONE), 1);
    private static final CredentialKeyring NEW_RING = new CredentialKeyring(Map.of(1, KEY_ONE, 2, KEY_TWO), 2);

    @Test
    void aFailedResealRollsBackEveryReplacedRowAndTheAuditLine(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation-tx.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            String original = new CredentialEnvelopes.DockerRegistry(OLD_RING)
                    .seal(new DockerRegistryCredentials("user", "secret"))
                    .ciphertext();
            UUID registry = UUID.randomUUID();
            insertRegistry(jdbc, registry, original);
            // Walked after docker_registry, so the valid row above is already replaced when this fails.
            insertCorruptSecretVariable(jdbc);

            AuditGapCounter gaps = new AuditGapCounter();
            RotateCredentialKeysUseCase rotation = useCase(fixture, jdbc, gaps);

            assertThrows(IllegalStateException.class, () -> rotation.rotate(caller(), true, 1, NOW));

            assertEquals(
                    original,
                    jdbc.queryForObject(
                            "SELECT secret_ciphertext FROM docker_registry WHERE tenant_id = ? AND id = ?",
                            String.class,
                            TENANT.toString(),
                            registry.toString()));
            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT key_version FROM docker_registry WHERE tenant_id = ? AND id = ?",
                            Integer.class,
                            TENANT.toString(),
                            registry.toString()));
            assertEquals(0, auditRows(jdbc), "the audit line must roll back with the rows it describes");
            assertEquals(1, gaps.count(), "the failed rotation still records that the operator asked");
        }
    }

    @Test
    void aSuccessfulRotationRewritesTheRowAndWritesItsAuditLineTogether(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation-ok.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            String original = new CredentialEnvelopes.DockerRegistry(OLD_RING)
                    .seal(new DockerRegistryCredentials("user", "secret"))
                    .ciphertext();
            UUID registry = UUID.randomUUID();
            insertRegistry(jdbc, registry, original);

            AuditGapCounter gaps = new AuditGapCounter();
            RotateCredentialKeysUseCase rotation = useCase(fixture, jdbc, gaps);

            RotateCredentialKeysUseCase.Rotation result = rotation.rotate(caller(), true, 1, NOW);

            assertEquals(2, result.activeVersion());
            assertEquals(1, result.reSealed());
            assertEquals(
                    new VersionCounts(0, 1, 0, 0, 0, 0, 0, 0), result.versions().get(2));
            String resealed = jdbc.queryForObject(
                    "SELECT secret_ciphertext FROM docker_registry WHERE tenant_id = ? AND id = ?",
                    String.class,
                    TENANT.toString(),
                    registry.toString());
            assertEquals(
                    2,
                    jdbc.queryForObject(
                            "SELECT key_version FROM docker_registry WHERE tenant_id = ? AND id = ?",
                            Integer.class,
                            TENANT.toString(),
                            registry.toString()));
            assertEquals(
                    new DockerRegistryCredentials("user", "secret"),
                    new CredentialEnvelopes.DockerRegistry(NEW_RING)
                            .open(new com.lightningpom.core.asset.SealedSecret(resealed, 2)));
            assertEquals(1, auditRows(jdbc), "the rotation is recorded in the same transaction as the rows");
            assertEquals(0, gaps.count());
            assertTrue(result.versions().keySet().contains(2));
        }
    }

    private static RotateCredentialKeysUseCase useCase(SqliteFixture fixture, JdbcTemplate jdbc, AuditGapCounter gaps) {
        return new RotateCredentialKeysUseCase(
                new JdbcCredentialRotationStore(jdbc),
                NEW_RING,
                admins(),
                new CredentialEnvelopes.AssetSecret(NEW_RING),
                new CredentialEnvelopes.DockerRegistry(NEW_RING),
                new CredentialEnvelopes.GitRepository(NEW_RING),
                new CredentialEnvelopes.BuildHook(NEW_RING),
                new CredentialEnvelopes.AlertChannel(NEW_RING),
                new CredentialEnvelopes.TenantVariable(NEW_RING),
                new CredentialEnvelopes.McpServer(NEW_RING),
                new JdbcAuditRecorder(jdbc, DatabaseVendor.SQLITE, "identity-access"),
                new SpringUnitOfWork(new DataSourceTransactionManager(fixture.dataSource())),
                gaps);
    }

    private static void insertRegistry(JdbcTemplate jdbc, UUID id, String ciphertext) {
        jdbc.update(
                "INSERT INTO docker_registry (tenant_id, id, host, username, secret_ciphertext, key_version,"
                        + " created_by, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                TENANT.toString(),
                id.toString(),
                "registry.example",
                "user",
                ciphertext,
                1,
                "operator",
                NOW.toEpochMilli());
    }

    private static void insertCorruptSecretVariable(JdbcTemplate jdbc) {
        jdbc.update(
                "INSERT INTO tenant_variable (tenant_id, var_key, plain_value, sealed_value, key_version,"
                        + " is_secret, created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by)"
                        + " VALUES (?, ?, NULL, ?, ?, TRUE, ?, ?, ?, ?)",
                TENANT.toString(),
                "CORRUPT",
                "v1:not-a-valid-envelope",
                1,
                NOW.toEpochMilli(),
                "operator",
                NOW.toEpochMilli(),
                "operator");
    }

    private static int auditRows(JdbcTemplate jdbc) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_event WHERE action = ? AND tenant_id = ?",
                Integer.class,
                RotateCredentialKeysUseCase.VERB,
                TENANT.toString());
        return count == null ? 0 : count;
    }

    private static Principal caller() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static PlatformAdminStore admins() {
        return new PlatformAdminStore() {
            @Override
            public boolean exists(UUID userId) {
                return true;
            }

            @Override
            public List<UUID> list() {
                return List.of();
            }

            @Override
            public void grant(UUID userId, String actor, Instant now) {}

            @Override
            public void revokeUnlessLast(UUID userId) {}
        };
    }

    private static byte[] key(byte fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, fill);
        return key;
    }
}
