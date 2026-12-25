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
package com.lightningpom.identity.infra.jdbc.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The grouped pages on InnoDB, where the roster queries have to agree with SQLite about what a "page"
 * means: one row per person, roles read afterwards, and the exact total counted before the window.
 *
 * <p>SQLite accepts almost any SQL; the two statements this class exercises are the ones with
 * {@code COUNT(DISTINCT …)}, {@code GROUP BY … ORDER BY MIN(…)} and {@code LIMIT ? OFFSET ?}, so a
 * dialect slip would otherwise only surface when a console page was opened against the cluster build.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlPagedRosterTest {

    static HikariDataSource dataSource;

    private static final List<UUID> CREATED_USERS = new ArrayList<>();
    private static final List<UUID> CREATED_TENANTS = new ArrayList<>();

    @BeforeAll
    static void connect() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(2);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
    }

    @AfterAll
    static void close() {
        // These rows are ours alone; leaving them behind would trip the roster-independent tests that
        // start from "DELETE FROM app_user" and would fail on a foreign key rather than on their subject.
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        for (UUID tenant : CREATED_TENANTS) {
            jdbc.update("DELETE FROM app_membership WHERE tenant_id = ?", tenant.toString());
        }
        for (UUID user : CREATED_USERS) {
            jdbc.update("DELETE FROM app_membership WHERE user_id = ?", user.toString());
            jdbc.update("DELETE FROM app_user WHERE id = ?", user.toString());
        }
        dataSource.close();
    }

    @Test
    void aRosterPageCutsOnPeopleAndKeepsTheirRoles() {
        JdbcUserStore store = new JdbcUserStore(new JdbcTemplate(dataSource));
        TenantId tenant = new TenantId(UUID.randomUUID());
        CREATED_TENANTS.add(tenant.value());
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        UUID alice = UUID.randomUUID();
        CREATED_USERS.add(alice);
        store.save(
                UserAccount.local(alice, "alice-" + suffix, "Alice", "h", Instant.now()),
                tenant,
                Set.of(Role.OPERATOR, Role.OBSERVER),
                Instant.now());
        UUID bob = UUID.randomUUID();
        CREATED_USERS.add(bob);
        store.save(
                UserAccount.local(bob, "bob-" + suffix, "Bob", "h", Instant.now()),
                tenant,
                Set.of(Role.OPERATOR),
                Instant.now());

        PageResult<UserStore.TenantMember> first =
                store.pageMembersIn(tenant, ResolvedScope.all(), "caller", new PageRequest(1, 1));

        assertEquals(2, first.total(), "the total counts people, not the two role rows alice holds");
        assertEquals(2, first.pages());
        assertEquals(
                List.of("alice-" + suffix),
                first.records().stream().map(UserStore.TenantMember::loginName).toList());
        assertEquals(
                Set.of(Role.OPERATOR, Role.OBSERVER), first.records().getFirst().roles());

        PageResult<UserStore.Membership> memberships = store.pageMembershipsOf(alice, new PageRequest(1, 20), "");
        assertEquals(1, memberships.total(), "alice belongs to exactly the tenant this test created");
        assertEquals(
                Set.of(Role.OPERATOR, Role.OBSERVER),
                memberships.records().getFirst().roles());
    }
}
