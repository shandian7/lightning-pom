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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The registration row on a real SQLite engine: pending is not confirmed, confirmation is one-shot, and the step
 * spend is the conditional statement the replay guard relies on.
 */
class JdbcMfaStoreTest {

    private static final Instant AT = Instant.parse("2026-11-12T08:00:00Z");

    private final Instant at = AT;

    @Test
    void aPendingSecretIsNotEnrolledUntilTheFirstCodeConfirmsIt(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mfa.db"))) {
            JdbcMfaStore store = new JdbcMfaStore(fixture.jdbc());
            UUID user = account(fixture, "mfa.owner");

            assertTrue(store.find(user).isEmpty());
            assertTrue(store.savePending(user, "v1:pending", Optional.empty(), at));

            MfaStoreRecord pending = record(store, user);
            assertFalse(pending.confirmed());
            assertEquals(0, pending.lastUsedStep());

            assertTrue(store.confirm(user, "v1:pending", 100, at.plusSeconds(1)));
            MfaStoreRecord confirmed = record(store, user);
            assertTrue(confirmed.confirmed());
            assertEquals(100, confirmed.lastUsedStep());
            assertFalse(
                    store.confirm(user, "v1:pending", 101, at.plusSeconds(2)),
                    "a second confirmation must not move the time");
        }
    }

    @Test
    void aStepCanBeSpentOnceAndOnlyForward(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mfa-step.db"))) {
            JdbcMfaStore store = new JdbcMfaStore(fixture.jdbc());
            UUID user = account(fixture, "mfa.owner");
            store.savePending(user, "v1:secret", Optional.empty(), at);
            store.confirm(user, "v1:secret", 100, at);

            assertFalse(store.consumeStep(user, "v1:secret", 99, at), "an older step is not a spend");
            assertTrue(store.consumeStep(user, "v1:secret", 101, at));
            assertFalse(store.consumeStep(user, "v1:secret", 101, at), "the same step cannot be spent twice");
            assertTrue(store.consumeStep(user, "v1:secret", 102, at));
            assertFalse(store.consumeStep(user, "v1:replacement", 103, at), "a stale login cannot spend a replacement");
        }
    }

    @Test
    void aConfirmedEnrollmentCannotBeClearedByALateBegin(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mfa-restart.db"))) {
            JdbcMfaStore store = new JdbcMfaStore(fixture.jdbc());
            UUID user = account(fixture, "mfa.owner");
            store.savePending(user, "v1:first", Optional.empty(), at);
            store.confirm(user, "v1:first", 50, at);

            assertFalse(store.savePending(user, "v1:second", Optional.empty(), at.plusSeconds(5)));
            assertFalse(store.savePending(user, "v1:second", Optional.of("v1:first"), at.plusSeconds(5)));

            MfaStoreRecord confirmed = record(store, user);
            assertTrue(confirmed.confirmed());
            assertEquals(50, confirmed.lastUsedStep());
            assertEquals("v1:first", confirmed.secretCiphertext());
        }
    }

    @Test
    void aPendingEnrollmentCanOnlyBeReplacedByItsCurrentRevision(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mfa-replace.db"))) {
            JdbcMfaStore store = new JdbcMfaStore(fixture.jdbc());
            UUID user = account(fixture, "mfa.owner");
            store.savePending(user, "v1:first", Optional.empty(), at);

            assertFalse(store.savePending(user, "v1:stale", Optional.of("v1:other"), at.plusSeconds(1)));
            assertTrue(store.savePending(user, "v1:second", Optional.of("v1:first"), at.plusSeconds(2)));
            assertFalse(store.confirm(user, "v1:first", 50, at.plusSeconds(3)));
            assertTrue(store.confirm(user, "v1:second", 50, at.plusSeconds(3)));
            assertFalse(store.deleteIfMatches(user, "v1:first"));
            assertTrue(store.deleteIfMatches(user, "v1:second"));
        }
    }

    @Test
    void deletingReportsWhetherThereWasARegistration(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mfa-delete.db"))) {
            JdbcMfaStore store = new JdbcMfaStore(fixture.jdbc());
            UUID user = account(fixture, "mfa.owner");
            store.savePending(user, "v1:secret", Optional.empty(), at);

            assertTrue(store.delete(user));
            assertFalse(store.delete(user));
            assertTrue(store.find(user).isEmpty());
        }
    }

    /**
     * V44 makes {@code app_user_mfa.user_id} a foreign key into {@code app_user}: an enrollment belongs to an
     * account that already exists, so the fixture writes that account first.
     */
    private static UUID account(SqliteFixture fixture, String login) {
        UUID id = UUID.randomUUID();
        new JdbcUserStore(fixture.jdbc())
                .save(UserAccount.local(id, login, login, "hash", AT), TenantId.STANDALONE, Set.of(Role.OBSERVER), AT);
        return id;
    }

    private static MfaStoreRecord record(JdbcMfaStore store, UUID user) {
        var found = store.find(user).orElseThrow();
        return new MfaStoreRecord(found.secretCiphertext(), found.confirmed(), found.lastUsedStep());
    }

    private record MfaStoreRecord(String secretCiphertext, boolean confirmed, long lastUsedStep) {}
}
