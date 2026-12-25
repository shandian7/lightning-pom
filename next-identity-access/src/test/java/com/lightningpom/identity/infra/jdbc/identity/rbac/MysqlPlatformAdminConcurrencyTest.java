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
package com.lightningpom.identity.infra.jdbc.identity.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.security.LastPlatformAdminException;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.rbac.JdbcPlatformAdminStore;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlPlatformAdminConcurrencyTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");
    private static HikariDataSource dataSource;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void connectAndMigrate() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(4);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterAll
    static void closeConnection() {
        dataSource.close();
    }

    @Test
    void twoConcurrentRevokesCannotRemoveBothAdministrators() throws Exception {
        jdbc.update("DELETE FROM platform_admin");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        seedUser(first);
        seedUser(second);
        DataSourceTransactionManager tx = new DataSourceTransactionManager(dataSource);
        JdbcPlatformAdminStore store = new JdbcPlatformAdminStore(jdbc, tx);
        store.grant(first, "test", AT);
        store.grant(second, "test", AT);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> firstResult = executor.submit(() -> revokeWhenReady(first, ready, start));
            Future<Boolean> secondResult = executor.submit(() -> revokeWhenReady(second, ready, start));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            int succeeded =
                    (firstResult.get(10, TimeUnit.SECONDS) ? 1 : 0) + (secondResult.get(10, TimeUnit.SECONDS) ? 1 : 0);
            assertEquals(1, succeeded, "exactly one of the two revokes may commit");
        }
        assertEquals(1, store.count());
    }

    private static boolean revokeWhenReady(UUID user, CountDownLatch ready, CountDownLatch start)
            throws InterruptedException {
        ready.countDown();
        start.await();
        try {
            new JdbcPlatformAdminStore(jdbc, new DataSourceTransactionManager(dataSource)).revokeUnlessLast(user);
            return true;
        } catch (LastPlatformAdminException _) {
            return false;
        }
    }

    private static void seedUser(UUID id) {
        jdbc.update(
                "INSERT INTO app_user (id, login_name, display_name, identity_source, status, created_at_epoch_millis)"
                        + " VALUES (?, ?, ?, 'LOCAL', 'ACTIVE', ?)",
                id.toString(),
                "admin-" + id,
                "admin",
                AT.toEpochMilli());
    }
}
