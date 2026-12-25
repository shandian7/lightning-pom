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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcOidcIdentityStoreTest {

    private static final String ISSUER = "https://id.example.test";
    private static final Instant AT = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void aBindingResolvesBySubjectAndStartsReportingItsLastLogin(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("oidc.db"))) {
            JdbcOidcIdentityStore store = new JdbcOidcIdentityStore(fixture.jdbc());
            UUID alice = account(fixture, "oidc.alice");

            assertTrue(store.bindIfAbsent(alice, ISSUER, "subject-alice", "alice@example.test", AT));
            assertEquals(alice, store.findUserId(ISSUER, "subject-alice").orElseThrow());
            assertNull(
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT last_login_at_epoch_millis FROM app_user_oidc WHERE subject = ?",
                                    Long.class,
                                    "subject-alice"),
                    "a binding is not a sign-in by itself");

            store.recordLogin(alice, ISSUER, "subject-alice", null, AT.plusSeconds(60));

            assertEquals(
                    AT.plusSeconds(60).toEpochMilli(),
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT last_login_at_epoch_millis FROM app_user_oidc WHERE subject = ?",
                                    Long.class,
                                    "subject-alice"));
            assertEquals(
                    "alice@example.test",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT email FROM app_user_oidc WHERE subject = ?", String.class, "subject-alice"),
                    "a later sign-in without an email keeps what the first one recorded");
        }
    }

    /**
     * The witness {@code ConstraintIndexInventoryTest} names for {@code uq_app_user_oidc_user}: one account has at
     * most one subject per issuer. A second binding is a refusal, not a quiet rebind.
     */
    @Test
    void oneAccountHasOneSubjectPerIssuer(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("oidc-unique.db"))) {
            JdbcOidcIdentityStore store = new JdbcOidcIdentityStore(fixture.jdbc());
            UUID alice = account(fixture, "oidc.alice");

            assertTrue(store.bindIfAbsent(alice, ISSUER, "subject-alice", null, AT));
            assertFalse(store.bindIfAbsent(alice, ISSUER, "another-subject", null, AT.plusSeconds(1)));
            assertEquals(alice, store.findUserId(ISSUER, "subject-alice").orElseThrow());
            assertTrue(store.findUserId(ISSUER, "another-subject").isEmpty());
        }
    }

    @Test
    void aSubjectCannotBeBoundToTwoAccounts(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("oidc-subject.db"))) {
            JdbcOidcIdentityStore store = new JdbcOidcIdentityStore(fixture.jdbc());
            UUID alice = account(fixture, "oidc.alice");
            UUID bob = account(fixture, "oidc.bob");

            assertTrue(store.bindIfAbsent(alice, ISSUER, "shared-subject", null, AT));
            assertFalse(store.bindIfAbsent(bob, ISSUER, "shared-subject", null, AT.plusSeconds(1)));
            assertEquals(alice, store.findUserId(ISSUER, "shared-subject").orElseThrow());
        }
    }

    @Test
    void theSameSubjectUnderAnotherIssuerIsAnotherPerson(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("oidc-issuer.db"))) {
            JdbcOidcIdentityStore store = new JdbcOidcIdentityStore(fixture.jdbc());
            UUID alice = account(fixture, "oidc.alice");
            UUID bob = account(fixture, "oidc.bob");

            assertTrue(store.bindIfAbsent(alice, ISSUER, "subject", null, AT));
            assertTrue(store.bindIfAbsent(bob, "https://other.example.test", "subject", null, AT));

            assertEquals(alice, store.findUserId(ISSUER, "subject").orElseThrow());
            assertEquals(
                    bob,
                    store.findUserId("https://other.example.test", "subject").orElseThrow());
        }
    }

    /**
     * Unbinding is scoped by account and issuer, so it names exactly the row a contested sign-in path wrote. The
     * second call reports there was nothing left, which is what the use case turns into its authored refusal.
     */
    @Test
    void unbindingRemovesOnlyThatAccountsBindingForThatIssuer(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("oidc-unbind.db"))) {
            JdbcOidcIdentityStore store = new JdbcOidcIdentityStore(fixture.jdbc());
            UUID alice = account(fixture, "oidc.alice");
            UUID bob = account(fixture, "oidc.bob");

            assertTrue(store.bindIfAbsent(alice, ISSUER, "subject-alice", null, AT));
            assertTrue(store.bindIfAbsent(bob, ISSUER, "subject-bob", null, AT));
            assertTrue(store.bindIfAbsent(alice, "https://other.example.test", "subject-alice", null, AT));

            assertTrue(store.unbind(alice, ISSUER));
            assertTrue(store.findUserId(ISSUER, "subject-alice").isEmpty(), "the named binding is gone");
            assertEquals(
                    bob,
                    store.findUserId(ISSUER, "subject-bob").orElseThrow(),
                    "another account's binding under the same issuer is untouched");
            assertEquals(
                    alice,
                    store.findUserId("https://other.example.test", "subject-alice")
                            .orElseThrow(),
                    "the same account's binding under another issuer is untouched");
            assertFalse(store.unbind(alice, ISSUER), "there is nothing left to remove");
        }
    }

    /**
     * V44 makes {@code app_user_oidc.user_id} a foreign key into {@code app_user}. A binding is written only
     * for an account the platform already resolved (the first successful sign-in matches an existing account
     * by claim; a later one finds the account by the binding), so the fixture writes the account row it names.
     */
    private static UUID account(SqliteFixture fixture, String login) {
        UUID id = UUID.randomUUID();
        new JdbcUserStore(fixture.jdbc())
                .save(UserAccount.local(id, login, login, "hash", AT), TenantId.STANDALONE, Set.of(Role.OBSERVER), AT);
        return id;
    }
}
