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
import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The one statement behind the request gates, on the real engine: the joined row and its absence.
 *
 * <p>The parts are written through their own adapters rather than hand-inserted SQL, so the columns this read
 * names are the columns the writers write; a schema change that forgot one of them fails here instead of on a
 * deployment. The statement count is measured because "one read per request" is the reason the class exists —
 * a faithful implementation that quietly read the account and the registration separately would still pass every
 * value assertion above.
 */
class JdbcSessionAccountStateStoreTest {

    private static final Instant AT = Instant.parse("2026-11-13T09:00:00Z");

    @Test
    void aLiveSessionCarriesTheAccountsRotationFlag(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("state-rotation.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            JdbcOperatorSessionRegistry sessions = new JdbcOperatorSessionRegistry(fixture.jdbc());
            UUID person = accountWith(users, "rotation.owed", true);
            String digest = digest();
            sessions.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);

            SessionAccountState state = new JdbcSessionAccountStateStore(fixture.jdbc())
                    .findForSession(digest, person)
                    .orElseThrow();

            assertEquals(person, state.userId());
            assertTrue(state.accountPresent());
            assertTrue(state.passwordChangeRequired(), "the reset flag was written on the account row");
            assertFalse(state.mfaEnrolled());
            assertFalse(state.mfaPending());
            assertEquals(AT, state.lastSeenAt());
        }
    }

    @Test
    void anUnknownDigestAndARemovedDigestBothAnswerNothing(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("state-absent.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            JdbcOperatorSessionRegistry sessions = new JdbcOperatorSessionRegistry(fixture.jdbc());
            JdbcSessionAccountStateStore store = new JdbcSessionAccountStateStore(fixture.jdbc());
            UUID person = accountWith(users, "session.gone", false);
            String digest = digest();

            assertTrue(store.findForSession(digest, person).isEmpty(), "nothing is registered yet");
            sessions.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);
            assertTrue(store.findForSession(digest, person).isPresent());
            sessions.remove(digest);
            assertTrue(
                    store.findForSession(digest, person).isEmpty(),
                    "logout removes the row; the next request must not be answered from a session that is gone");
        }
    }

    @Test
    void theDigestMustBelongToTheAccountItIsAskedAbout(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("state-binding.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            JdbcOperatorSessionRegistry sessions = new JdbcOperatorSessionRegistry(fixture.jdbc());
            JdbcSessionAccountStateStore store = new JdbcSessionAccountStateStore(fixture.jdbc());
            UUID owner = accountWith(users, "session.owner", false);
            UUID other = accountWith(users, "session.other", false);
            String digest = digest();
            sessions.register(UUID.randomUUID(), owner, TenantId.STANDALONE, digest, AT);

            assertTrue(store.findForSession(digest, owner).isPresent());
            assertTrue(
                    store.findForSession(digest, other).isEmpty(),
                    "a digest found without the account predicate could answer for a principal it does not name");
        }
    }

    @Test
    void aPendingRegistrationIsPendingAndNotEnrolled(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("state-pending.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            JdbcMfaStore registrations = new JdbcMfaStore(fixture.jdbc());
            JdbcSessionAccountStateStore store = new JdbcSessionAccountStateStore(fixture.jdbc());
            UUID person = accountWith(users, "mfa.pending", false);
            String digest = digest();
            new JdbcOperatorSessionRegistry(fixture.jdbc())
                    .register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);
            registrations.savePending(person, "sealed-secret", Optional.empty(), AT);

            SessionAccountState state = store.findForSession(digest, person).orElseThrow();

            assertFalse(state.mfaEnrolled(), "a pending registration is not a second factor yet");
            assertTrue(state.mfaPending());
        }
    }

    @Test
    void aConfirmedRegistrationIsEnrolled(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("state-confirmed.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            JdbcMfaStore registrations = new JdbcMfaStore(fixture.jdbc());
            JdbcSessionAccountStateStore store = new JdbcSessionAccountStateStore(fixture.jdbc());
            UUID person = accountWith(users, "mfa.confirmed", false);
            String digest = digest();
            new JdbcOperatorSessionRegistry(fixture.jdbc())
                    .register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);
            registrations.savePending(person, "sealed-secret", Optional.empty(), AT);
            assertTrue(registrations.confirm(person, "sealed-secret", 1, AT));

            SessionAccountState state = store.findForSession(digest, person).orElseThrow();

            assertTrue(state.mfaEnrolled());
            assertFalse(state.mfaPending());
        }
    }

    @Test
    void anAccountMissingWhileTheSessionRemainsIsAnsweredAsAbsent(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("state-orphan.db"))) {
            JdbcOperatorSessionRegistry sessions = new JdbcOperatorSessionRegistry(fixture.jdbc());
            JdbcSessionAccountStateStore store = new JdbcSessionAccountStateStore(fixture.jdbc());
            UUID person = UUID.randomUUID();
            String digest = digest();
            // V44 refuses an operator_session row whose account does not exist, and this test is about exactly
            // that row remaining readable: the state the gate has to answer conservatively about (a session
            // written before the key existed, or by somebody editing the database). The trigger is dropped on
            // this fixture so the corrupted state can be built; the adapter's answer is what is measured.
            fixture.jdbc().execute("DROP TRIGGER trg_operator_session_user_insert");
            sessions.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);

            SessionAccountState state = store.findForSession(digest, person).orElseThrow();

            assertEquals(person, state.userId(), "the session row still names the account");
            assertFalse(state.accountPresent(), "the account row is gone; the gates answer conservatively");
            assertFalse(state.passwordChangeRequired());
            assertFalse(state.mfaEnrolled());
            assertFalse(state.mfaPending());
        }
    }

    @Test
    void theLastSeenValueMovesWhenTheRegistryTouchesTheRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("state-touch.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            JdbcOperatorSessionRegistry sessions = new JdbcOperatorSessionRegistry(fixture.jdbc());
            JdbcSessionAccountStateStore store = new JdbcSessionAccountStateStore(fixture.jdbc());
            UUID person = accountWith(users, "touch.measured", false);
            String digest = digest();
            sessions.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);

            sessions.touch(digest, AT.plusSeconds(120));

            assertEquals(
                    AT.plusSeconds(120),
                    store.findForSession(digest, person).orElseThrow().lastSeenAt(),
                    "the filter decides whether to touch from this value, so it has to be the row's value");
        }
    }

    @Test
    void oneCallIssuesOneQuery(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("state-query-count.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            UUID person = accountWith(users, "query.count", false);
            String digest = digest();
            new JdbcOperatorSessionRegistry(fixture.jdbc())
                    .register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);
            CountingJdbcTemplate jdbc = new CountingJdbcTemplate(fixture.dataSource());
            JdbcSessionAccountStateStore store = new JdbcSessionAccountStateStore(jdbc);

            store.findForSession(digest, person);
            store.findForSession(digest, person);

            assertEquals(2, jdbc.queries, "the state is one statement, and the filter calls it once per request");
        }
    }

    private static UUID accountWith(JdbcUserStore users, String login, boolean rotationRequired) {
        UUID id = UUID.randomUUID();
        UserAccount account = rotationRequired
                ? UserAccount.localAwaitingRotation(id, login, login, "hash", AT)
                : UserAccount.local(id, login, login, "hash", AT);
        users.save(account, TenantId.STANDALONE, Set.of(Role.OPERATOR), AT);
        return id;
    }

    private static String digest() {
        return SessionTokens.digestOf("operator-token-" + UUID.randomUUID());
    }

    /** Counts the adapter's statement calls so "one read" is measured, not read off the source. */
    private static final class CountingJdbcTemplate extends JdbcTemplate {

        private int queries;

        private CountingJdbcTemplate(DataSource dataSource) {
            super(dataSource);
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            queries++;
            return super.query(sql, rowMapper, args);
        }
    }
}
