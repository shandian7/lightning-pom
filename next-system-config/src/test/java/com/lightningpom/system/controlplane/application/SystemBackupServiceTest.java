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
package com.lightningpom.system.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.system.SystemBackup;
import com.lightningpom.core.system.SystemBackupStore;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.system.core.system.SystemBackupKey;
import com.lightningpom.system.core.system.SystemBackupObjectStore;
import com.lightningpom.system.core.system.SystemBackupUnavailableException;
import com.lightningpom.system.core.usecase.RecordingAudit;
import com.lightningpom.system.infra.jdbc.system.JdbcPlatformDatabase;
import com.lightningpom.system.infra.jdbc.system.JdbcSystemBackupStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class SystemBackupServiceTest {

    @TempDir
    Path dir;

    @AfterEach
    void clearPermissions() {
        PermissionContext.clear();
    }

    @Test
    void createRestoreAndDeleteRoundTripWithTheIndependentKey() throws Exception {
        JdbcTemplate jdbc = jdbc();
        SystemBackupStore store = new JdbcSystemBackupStore(jdbc);
        SystemBackupKey key = new SystemBackupKey(new byte[32]);
        SystemBackupService service = service(jdbc, store, key);
        admin(true);

        SystemBackup created = service.create("admin", "nightly", Instant.now());
        assertTrue(Files.exists(Path.of(created.storagePath())));
        assertEquals(SystemBackup.Status.READY, created.status());
        assertEquals(1, service.list().size());

        SystemBackupService.RestoreResult restored = service.restore("admin", created.id(), Instant.now());
        assertTrue(restored.restartRequired());
        assertTrue(Files.exists(Path.of(restored.stagingPath()).resolve("database.db")));
        assertTrue(Files.exists(Path.of(restored.stagingPath()).resolve("RESTORE-REQUIRED.txt")));
        assertEquals(
                SystemBackup.Status.RESTORE_STAGED,
                store.find(created.id()).orElseThrow().status());

        service.delete("admin", created.id(), Instant.now());
        assertTrue(store.find(created.id()).isEmpty());
        assertTrue(Files.notExists(Path.of(created.storagePath())));
    }

    @Test
    void aNonAdminCannotEvenListAndAKeylessServiceRefusesToCreate() {
        JdbcTemplate jdbc = jdbc();
        SystemBackupStore store = new JdbcSystemBackupStore(jdbc);
        admin(false);
        assertThrows(
                AuthorizationException.class,
                () -> service(jdbc, store, new SystemBackupKey(new byte[32])).list());

        admin(true);
        SystemBackupService keyless = service(jdbc, store, null);
        assertThrows(SystemBackupUnavailableException.class, () -> keyless.create("admin", null, Instant.now()));
    }

    @Test
    void anotherKeyCannotOpenTheArchive() {
        JdbcTemplate jdbc = jdbc();
        SystemBackupStore store = new JdbcSystemBackupStore(jdbc);
        admin(true);
        SystemBackup created =
                service(jdbc, store, new SystemBackupKey(new byte[32])).create("admin", null, Instant.now());
        byte[] other = new byte[32];
        other[0] = 1;
        SystemBackupService wrong = service(jdbc, store, new SystemBackupKey(other));

        assertThrows(IllegalStateException.class, () -> wrong.restore("admin", created.id(), Instant.now()));
    }

    /** A file that lost bytes (or was swapped) must be refused before anything is staged. */
    @Test
    void aDamagedBackupFileIsRefusedByItsDigestAndStaysReady() throws Exception {
        JdbcTemplate jdbc = jdbc();
        SystemBackupStore store = new JdbcSystemBackupStore(jdbc);
        SystemBackupService service = service(jdbc, store, new SystemBackupKey(new byte[32]));
        admin(true);
        SystemBackup created = service.create("admin", null, Instant.now());
        Path archive = Path.of(created.storagePath());
        byte[] bytes = Files.readAllBytes(archive);
        Files.write(archive, Arrays.copyOf(bytes, Math.max(1, bytes.length - 8)));

        IllegalStateException refused =
                assertThrows(IllegalStateException.class, () -> service.restore("admin", created.id(), Instant.now()));

        assertTrue(refused.getMessage().contains("SHA-256"), refused.getMessage());
        assertEquals(
                SystemBackup.Status.READY,
                store.find(created.id()).orElseThrow().status(),
                "a refused restore must not mark the row staged");
    }

    @Test
    void aMirroredBackupRestoresWhenTheLocalFileIsGone() throws Exception {
        JdbcTemplate jdbc = jdbc();
        SystemBackupStore store = new JdbcSystemBackupStore(jdbc);
        Map<String, byte[]> objects = new HashMap<>();
        SystemBackupObjectStore mirror = new SystemBackupObjectStore() {
            @Override
            public void put(String key, byte[] bytes) {
                objects.put(key, bytes.clone());
            }

            @Override
            public byte[] get(String key) {
                return objects.get(key).clone();
            }

            @Override
            public void delete(String key) {
                objects.remove(key);
            }
        };
        admin(true);
        SystemBackup created =
                service(jdbc, store, new SystemBackupKey(new byte[32]), mirror).create("admin", null, Instant.now());
        assertTrue(objects.containsKey(created.remoteKey()));

        Files.delete(Path.of(created.storagePath()));
        SystemBackupService.RestoreResult restored = service(jdbc, store, new SystemBackupKey(new byte[32]), mirror)
                .restore("admin", created.id(), Instant.now());
        assertTrue(Files.exists(Path.of(restored.stagingPath()).resolve("database.db")));

        service(jdbc, store, new SystemBackupKey(new byte[32]), mirror).delete("admin", created.id(), Instant.now());
        assertTrue(objects.isEmpty());
    }

    private SystemBackupService service(JdbcTemplate jdbc, SystemBackupStore store, SystemBackupKey key) {
        return service(jdbc, store, key, null);
    }

    private SystemBackupService service(
            JdbcTemplate jdbc, SystemBackupStore store, SystemBackupKey key, SystemBackupObjectStore objects) {
        return new SystemBackupService(
                new JdbcPlatformDatabase(jdbc),
                store,
                key,
                dir.resolve("backups"),
                objects,
                new RecordingAudit(),
                new UnitOfWork() {
                    @Override
                    public <T> T run(Supplier<T> work) {
                        return work.get();
                    }
                });
    }

    private JdbcTemplate jdbc() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("platform.db"));
        new FlywayMigrator(dataSource);
        return new JdbcTemplate(dataSource);
    }

    private static void admin(boolean platformAdmin) {
        PermissionContext.set(new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), platformAdmin, List.of()));
    }

    private static final class RecordingAudit implements AuditRecorder {
        @Override
        public void append(AuditEvent event) {}

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
