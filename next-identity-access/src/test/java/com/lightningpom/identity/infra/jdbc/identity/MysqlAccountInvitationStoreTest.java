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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.InvitationRecord;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.identity.JdbcTenantStore;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The invitation table's claims on InnoDB, mirroring {@link JdbcAccountInvitationStoreTest} case for case.
 *
 * <p>The point is the SQL, which is portable only until someone writes a dialect-specific statement: the digest
 * unique index and the conditional UPDATE behind {@code redeem} are the two claims that decide whether a secret
 * can be spent twice, and they are exercised here on the engine the cluster ships on rather than assumed from
 * the SQLite run.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlAccountInvitationStoreTest {

    private static final Instant AT = Instant.parse("2026-11-13T09:00:00Z");
    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f1"));
    private static final TenantId ELSEWHERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f2"));

    static HikariDataSource dataSource;

    @BeforeAll
    static void connect() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(1);
        dataSource = new HikariDataSource(config);
        // Migrates here rather than relying on another test class having run first: on an empty
        // database the JUnit class order decides, and this class lost that race.
        new FlywayMigrator(dataSource);
    }

    @AfterAll
    static void close() {
        dataSource.close();
    }

    @BeforeEach
    void clearTheTable() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM account_invitation");
            statement.execute("DELETE FROM tenant_status");
            statement.execute("DELETE FROM tenant");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot clear account_invitation", e);
        }
    }

    @Test
    void aSavedInvitationReadsBackByDigestAndByPublicId() {
        JdbcAccountInvitationStore store = store();
        InvitationRecord record = record("alice", "digest-a", AT.plusSeconds(3600));

        store.save(record);

        InvitationRecord byDigest = store.find("digest-a").orElseThrow();
        assertEquals("alice", byDigest.loginName());
        assertEquals(Set.of(Role.OWNER, Role.OPERATOR), byDigest.roles());
        assertEquals(HOME, byDigest.tenant());
        assertTrue(store.findById(record.id(), HOME).isPresent());
        assertTrue(
                store.findById(record.id(), ELSEWHERE).isEmpty(),
                "an id only answers inside the tenant that owns the invitation");
    }

    @Test
    void oneDigestBelongsToOneInvitationOnly() {
        JdbcAccountInvitationStore store = store();
        store.save(record("alice", "same-digest", AT.plusSeconds(3600)));

        assertThrows(
                DataAccessException.class,
                () -> store.save(record("bob", "same-digest", AT.plusSeconds(3600))),
                "two rows under one digest would make 'which invitation is this secret' ambiguous");
    }

    @Test
    void redeemClaimsExactlyOnce() {
        JdbcAccountInvitationStore store = store();
        InvitationRecord record = record("alice", "digest-b", AT.plusSeconds(3600));
        store.save(record);

        assertEquals(1, store.redeem(record.id(), "digest-b", AT), "the first acceptor takes the row");
        assertEquals(0, store.redeem(record.id(), "digest-b", AT), "the second finds nothing to claim");
        assertFalse(store.find("digest-b").orElseThrow().usable(AT), "and the row now reads as accepted");
        assertTrue(
                store.pageInTenant(HOME, ResolvedScope.all(), "caller", PageRequest.of(1, 200))
                        .records()
                        .isEmpty(),
                "an accepted invitation leaves the pending list");
    }

    @Test
    void anInvitationFromASuspendedTenantCannotBeClaimed() {
        JdbcAccountInvitationStore store = store();
        JdbcTenantStore tenants = new JdbcTenantStore(new JdbcTemplate(dataSource));
        tenants.create(HOME, "Suspended", AT);
        tenants.setStatus(HOME, TenantStatus.SUSPENDED);
        InvitationRecord record = record("alice", "digest-suspended", AT.plusSeconds(3600));
        store.save(record);

        assertEquals(0, store.redeem(record.id(), "digest-suspended", AT));
        assertTrue(store.find("digest-suspended").orElseThrow().usable(AT));
    }

    @Test
    void anExpiredInvitationCannotBeClaimedEvenByTheDigestItWasIssuedWith() {
        JdbcAccountInvitationStore store = store();
        InvitationRecord record = record("alice", "digest-c", AT.plusSeconds(10));
        store.save(record);

        assertEquals(
                0,
                store.redeem(record.id(), "digest-c", AT.plusSeconds(11)),
                "the expiry comparison is inside the claim, so a row read a moment earlier cannot slip through");
    }

    @Test
    void aWrongDigestCannotClaimSomebodyElsesRow() {
        JdbcAccountInvitationStore store = store();
        InvitationRecord record = record("alice", "digest-d", AT.plusSeconds(3600));
        store.save(record);

        assertEquals(0, store.redeem(record.id(), "digest-not-it", AT));
    }

    @Test
    void revokeIsTenantBoundedAndIdempotentAtTheStatement() {
        JdbcAccountInvitationStore store = store();
        InvitationRecord record = record("alice", "digest-e", AT.plusSeconds(3600));
        store.save(record);

        assertEquals(0, store.revoke(record.id(), ELSEWHERE, AT), "another tenant cannot revoke this row");
        assertEquals(1, store.revoke(record.id(), HOME, AT));
        assertEquals(0, store.revoke(record.id(), HOME, AT), "a second revoke writes nothing");
        assertTrue(store.pageInTenant(HOME, ResolvedScope.all(), "caller", PageRequest.of(1, 200))
                .records()
                .isEmpty());
    }

    @Test
    void thePendingListIsNewestFirstAndDropsAcceptedAndRevokedRows() {
        JdbcAccountInvitationStore store = store();
        InvitationRecord older = record("older", "digest-f", AT.plusSeconds(3600), AT);
        InvitationRecord newer = record("newer", "digest-g", AT.plusSeconds(3600), AT.plusSeconds(60));
        InvitationRecord accepted = record("accepted", "digest-h", AT.plusSeconds(3600), AT.plusSeconds(30));
        InvitationRecord revoked = record("revoked", "digest-i", AT.plusSeconds(3600), AT.plusSeconds(20));
        store.save(older);
        store.save(newer);
        store.save(accepted);
        store.save(revoked);
        store.redeem(accepted.id(), "digest-h", AT);
        store.revoke(revoked.id(), HOME, AT);

        assertEquals(
                List.of("newer", "older"),
                store.pageInTenant(HOME, ResolvedScope.all(), "caller", PageRequest.of(1, 200)).records().stream()
                        .map(InvitationRecord::loginName)
                        .toList());
    }

    private static JdbcAccountInvitationStore store() {
        return new JdbcAccountInvitationStore(new JdbcTemplate(dataSource));
    }

    private static InvitationRecord record(String login, String digest, Instant expiresAt) {
        return record(login, digest, expiresAt, AT);
    }

    private static InvitationRecord record(String login, String digest, Instant expiresAt, Instant createdAt) {
        return new InvitationRecord(
                UUID.randomUUID(),
                digest,
                HOME,
                login,
                login.toUpperCase(Locale.ROOT),
                Set.of(Role.OWNER, Role.OPERATOR),
                UUID.randomUUID().toString(),
                createdAt,
                expiresAt,
                null,
                null);
    }
}
