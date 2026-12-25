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
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.identity.JdbcTenantStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/**
 * The invitation table on a real engine.
 *
 * <p>Two assertions carry the design: the digest unique index refuses a second row (a secret must name one
 * invitation), and {@code redeem} is a conditional UPDATE whose zero is the loss condition - so two acceptors
 * cannot both win and an expired row cannot be claimed by a caller that read it a moment earlier.
 */
class JdbcAccountInvitationStoreTest {

    private static final Instant AT = Instant.parse("2026-11-13T09:00:00Z");
    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f1"));
    private static final TenantId ELSEWHERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f2"));

    @Test
    void aSavedInvitationReadsBackByDigestAndByPublicId(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invitation-read.db"))) {
            JdbcAccountInvitationStore store = new JdbcAccountInvitationStore(fixture.jdbc());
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
    }

    @Test
    void oneDigestBelongsToOneInvitationOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invitation-digest.db"))) {
            JdbcAccountInvitationStore store = new JdbcAccountInvitationStore(fixture.jdbc());
            store.save(record("alice", "same-digest", AT.plusSeconds(3600)));

            assertThrows(
                    DataAccessException.class,
                    () -> store.save(record("bob", "same-digest", AT.plusSeconds(3600))),
                    "two rows under one digest would make 'which invitation is this secret' ambiguous");
        }
    }

    @Test
    void redeemClaimsExactlyOnce(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invitation-redeem.db"))) {
            JdbcAccountInvitationStore store = new JdbcAccountInvitationStore(fixture.jdbc());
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
    }

    @Test
    void anInvitationFromASuspendedTenantCannotBeClaimed(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invitation-suspended.db"))) {
            JdbcAccountInvitationStore store = new JdbcAccountInvitationStore(fixture.jdbc());
            JdbcTenantStore tenants = new JdbcTenantStore(fixture.jdbc());
            tenants.create(HOME, "Suspended", AT);
            tenants.setStatus(HOME, TenantStatus.SUSPENDED);
            InvitationRecord record = record("alice", "digest-suspended", AT.plusSeconds(3600));
            store.save(record);

            assertEquals(0, store.redeem(record.id(), "digest-suspended", AT));
            assertTrue(store.find("digest-suspended").orElseThrow().usable(AT));
        }
    }

    @Test
    void anExpiredInvitationCannotBeClaimedEvenByTheDigestItWasIssuedWith(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invitation-expired.db"))) {
            JdbcAccountInvitationStore store = new JdbcAccountInvitationStore(fixture.jdbc());
            InvitationRecord record = record("alice", "digest-c", AT.plusSeconds(10));
            store.save(record);

            assertEquals(
                    0,
                    store.redeem(record.id(), "digest-c", AT.plusSeconds(11)),
                    "the expiry comparison is inside the claim, so a row read a moment earlier cannot slip through");
        }
    }

    @Test
    void aWrongDigestCannotClaimSomebodyElsesRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invitation-wrong-digest.db"))) {
            JdbcAccountInvitationStore store = new JdbcAccountInvitationStore(fixture.jdbc());
            InvitationRecord record = record("alice", "digest-d", AT.plusSeconds(3600));
            store.save(record);

            assertEquals(0, store.redeem(record.id(), "digest-not-it", AT));
        }
    }

    @Test
    void revokeIsTenantBoundedAndIdempotentAtTheStatement(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invitation-revoke.db"))) {
            JdbcAccountInvitationStore store = new JdbcAccountInvitationStore(fixture.jdbc());
            InvitationRecord record = record("alice", "digest-e", AT.plusSeconds(3600));
            store.save(record);

            assertEquals(0, store.revoke(record.id(), ELSEWHERE, AT), "another tenant cannot revoke this row");
            assertEquals(1, store.revoke(record.id(), HOME, AT));
            assertEquals(0, store.revoke(record.id(), HOME, AT), "a second revoke writes nothing");
            assertTrue(store.pageInTenant(HOME, ResolvedScope.all(), "caller", PageRequest.of(1, 200))
                    .records()
                    .isEmpty());
        }
    }

    @Test
    void thePendingListIsNewestFirstAndDropsAcceptedAndRevokedRows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invitation-list.db"))) {
            JdbcAccountInvitationStore store = new JdbcAccountInvitationStore(fixture.jdbc());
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
