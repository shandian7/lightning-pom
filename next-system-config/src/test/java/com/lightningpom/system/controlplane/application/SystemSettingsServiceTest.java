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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.system.core.usecase.RecordingAudit;
import com.lightningpom.system.infra.jdbc.system.JdbcPlatformDatabase;
import com.lightningpom.system.infra.jdbc.system.JdbcSystemSettingsStore;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class SystemSettingsServiceTest {

    @TempDir
    Path dir;

    @AfterEach
    void clear() {
        PermissionContext.clear();
    }

    @Test
    void defaultsCanBeReadAndTypedValuesCanBeWritten() {
        SystemSettingsService service = service();
        admin(true);

        assertEquals("LightningPom", service.config().get("site.name"));

        Map<String, String> updated = service.update(
                "admin", Map.of("site.name", "Ops", "site.base-url", "https://ops.example.com"), Instant.now());

        assertEquals("Ops", updated.get("site.name"));
        assertEquals("https://ops.example.com", updated.get("site.base-url"));
        assertEquals("Ops", service.config().get("site.name"));
    }

    @Test
    void unknownKeysAndBadUrlsAreRefusedBeforeTheTable() {
        SystemSettingsService service = service();
        admin(true);

        assertThrows(
                IllegalArgumentException.class, () -> service.update("admin", Map.of("other", "x"), Instant.now()));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.update("admin", Map.of("site.base-url", "ftp://x"), Instant.now()));
        assertThrows(
                IllegalArgumentException.class, () -> service.update("admin", Map.of("site.name", " "), Instant.now()));
    }

    @Test
    void metricRetentionIsTypedAndFallsBackToTheDocumentedDefault() {
        SystemSettingsService service = service();
        admin(true);

        assertEquals(Duration.ofHours(24), service.retention().raw());
        assertEquals(Duration.ofDays(7), service.retention().rollup());

        service.update(
                "admin",
                Map.of("metrics.raw-retention-hours", "48", "metrics.rollup-retention-days", "14"),
                Instant.now());
        assertEquals(Duration.ofHours(48), service.retention().raw());
        assertEquals(Duration.ofDays(14), service.retention().rollup());

        assertThrows(
                IllegalArgumentException.class,
                () -> service.update("admin", Map.of("metrics.raw-retention-hours", "0"), Instant.now()));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.update("admin", Map.of("metrics.raw-retention-hours", "169"), Instant.now()));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.update("admin", Map.of("metrics.rollup-retention-days", "1"), Instant.now()));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.update("admin", Map.of("metrics.rollup-retention-days", "31"), Instant.now()));
    }

    @Test
    void theSchedulerCanReadRetentionWithoutBeingAPlatformAdministrator() {
        SystemSettingsService service = service();
        admin(false);

        assertEquals(Duration.ofHours(24), service.retention().raw());
    }

    @Test
    void aTenantAdministratorCannotReadOrWritePlatformSettings() {
        SystemSettingsService service = service();
        admin(false);

        assertThrows(AuthorizationException.class, service::config);
        assertThrows(
                AuthorizationException.class, () -> service.update("admin", Map.of("site.name", "Ops"), Instant.now()));
    }

    private SystemSettingsService service() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("settings.db"));
        new FlywayMigrator(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        return new SystemSettingsService(
                new JdbcSystemSettingsStore(jdbc),
                new JdbcPlatformDatabase(jdbc),
                new RecordingAudit(),
                new UnitOfWork() {
                    @Override
                    public <T> T run(Supplier<T> work) {
                        return work.get();
                    }
                });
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
