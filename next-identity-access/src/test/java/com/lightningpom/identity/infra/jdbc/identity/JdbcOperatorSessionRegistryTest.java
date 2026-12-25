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
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/**
 * The registry on a real engine, including the unique digest that makes a token name one row.
 *
 * <p>The collision witness is here rather than in {@code ConstraintIndexInventoryTest}: that class only checks
 * that a witness exists, and what has to be measured is that the engine refuses the second row.
 */
class JdbcOperatorSessionRegistryTest {

    private static final Instant AT = Instant.parse("2026-11-12T09:00:00Z");
    private static final TenantId ABROAD = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e5"));

    @Test
    void oneDigestBelongsToOneSessionOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("session-digest.db"))) {
            JdbcOperatorSessionRegistry registry = new JdbcOperatorSessionRegistry(fixture.jdbc());
            UUID person = account(fixture, "session.digest");
            String digest = digest('a');

            registry.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);

            assertThrows(
                    DataAccessException.class,
                    () -> registry.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT),
                    "a second session presenting the same digest would make 'which row is this' ambiguous");
        }
    }

    @Test
    void aRegisteredSessionIsLiveUntilRemoved(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("session-live.db"))) {
            JdbcOperatorSessionRegistry registry = new JdbcOperatorSessionRegistry(fixture.jdbc());
            UUID person = account(fixture, "session.live");
            String digest = digest('b');

            assertFalse(registry.isLive(digest), "nothing is registered yet");
            registry.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);
            assertTrue(registry.isLive(digest));

            registry.remove(digest);
            assertFalse(registry.isLive(digest), "logout removes the row the next request would have found");
        }
    }

    @Test
    void activityIsWrittenAtMostOncePerTouchInterval(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("session-touch.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            JdbcOperatorSessionRegistry registry = new JdbcOperatorSessionRegistry(fixture.jdbc());
            UUID person = UUID.randomUUID();
            users.save(
                    UserAccount.local(person, "touch.user", "Touch", "hash", AT),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    AT);
            String digest = digest('c');
            registry.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);

            registry.touch(digest, AT.plusSeconds(30));
            assertTrue(
                    registry.listInTenant(TenantId.STANDALONE, AT.plusSeconds(1))
                            .isEmpty(),
                    "the write inside the interval must be a no-op, not a per-request write");

            registry.touch(digest, AT.plusSeconds(61));
            assertEquals(
                    1,
                    registry.listInTenant(TenantId.STANDALONE, AT.plusSeconds(60))
                            .size(),
                    "past the interval the row's last-seen moves");
        }
    }

    @Test
    void movingASessionFollowsItIntoTheTenantItNowStandsIn(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("session-move.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            JdbcOperatorSessionRegistry registry = new JdbcOperatorSessionRegistry(fixture.jdbc());
            UUID person = UUID.randomUUID();
            users.save(
                    UserAccount.local(person, "move.user", "Move", "hash", AT),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    AT);
            String digest = digest('d');
            registry.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest, AT);

            registry.move(digest, ABROAD, AT.plusSeconds(5));

            assertTrue(
                    registry.listInTenant(TenantId.STANDALONE, AT).isEmpty(),
                    "the old tenant must not keep showing a session that left it");
            assertEquals(
                    1, registry.listInTenant(ABROAD, AT).size(), "and the new tenant's roster is where it now appears");
        }
    }

    @Test
    void oneNamedSessionIsBoundedByTheCallersTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("session-remove.db"))) {
            JdbcOperatorSessionRegistry registry = new JdbcOperatorSessionRegistry(fixture.jdbc());
            UUID person = account(fixture, "session.removed");
            UUID session = UUID.randomUUID();
            String digest = digest('e');
            registry.register(session, person, TenantId.STANDALONE, digest, AT);

            assertEquals(
                    0,
                    registry.removeInTenant(session, ABROAD),
                    "an id from another tenant deletes nothing and does not confirm the row exists");
            assertTrue(registry.isLive(digest));

            assertEquals(1, registry.removeInTenant(session, TenantId.STANDALONE));
            assertFalse(registry.isLive(digest));
        }
    }

    @Test
    void aRoleChangeEndsOnlyTheTenantItHappenedInAndSuspensionEndsThemAll(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("session-revoke.db"))) {
            JdbcOperatorSessionRegistry registry = new JdbcOperatorSessionRegistry(fixture.jdbc());
            UUID person = account(fixture, "session.roles");
            registry.register(UUID.randomUUID(), person, TenantId.STANDALONE, digest('f'), AT);
            registry.register(UUID.randomUUID(), person, ABROAD, digest('g'), AT);

            assertEquals(
                    1,
                    registry.revokeInTenant(person, TenantId.STANDALONE),
                    "the role change names one tenant; the other session keeps working");
            assertTrue(registry.isLive(digest('g')));

            assertEquals(1, registry.revokeAll(person), "suspension is global because the account is");
            assertFalse(registry.isLive(digest('g')));
        }
    }

    @Test
    void theListJoinsTheAccountNameAndKeepsOnlyRecentRows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("session-list.db"))) {
            JdbcUserStore users = new JdbcUserStore(fixture.jdbc());
            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            users.save(
                    UserAccount.local(alice, "alice", "Alice", "hash", AT),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    AT);
            users.save(
                    UserAccount.local(bob, "bob", "Bob", "hash", AT), TenantId.STANDALONE, Set.of(Role.OBSERVER), AT);

            JdbcOperatorSessionRegistry registry = new JdbcOperatorSessionRegistry(fixture.jdbc());
            registry.register(UUID.randomUUID(), alice, TenantId.STANDALONE, digest('h'), AT);
            registry.register(UUID.randomUUID(), bob, TenantId.STANDALONE, digest('i'), AT.plusSeconds(10));

            List<SessionRegistry.Session> all = registry.listInTenant(TenantId.STANDALONE, AT);
            assertEquals(
                    List.of("bob", "alice"),
                    all.stream().map(SessionRegistry.Session::loginName).toList(),
                    "newest activity first, and the name comes from the account row rather than a second query");
            assertEquals("Bob", all.getFirst().displayName());

            assertTrue(
                    registry.listInTenant(TenantId.STANDALONE, AT.plusSeconds(11))
                            .isEmpty(),
                    "a row older than the window is not shown as online");
        }
    }

    @Test
    void staleRowsAreCollectedOnTheWriteThatAsksForIt(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("session-stale.db"))) {
            JdbcOperatorSessionRegistry registry = new JdbcOperatorSessionRegistry(fixture.jdbc());
            registry.register(
                    UUID.randomUUID(), account(fixture, "session.stale"), TenantId.STANDALONE, digest('j'), AT);
            registry.register(
                    UUID.randomUUID(),
                    account(fixture, "session.stale.young"),
                    TenantId.STANDALONE,
                    digest('k'),
                    AT.plusSeconds(60));

            assertEquals(1, registry.deleteStale(AT.plusSeconds(1)));
            assertFalse(registry.isLive(digest('j')));
            assertTrue(registry.isLive(digest('k')), "the collector removes only what is older than its line");
        }
    }

    /**
     * V44 makes {@code operator_session.user_id} a foreign key into {@code app_user}. Every production path
     * opens a session for an authenticated principal, so a test that wants a live session writes the account
     * row it names: the schema is part of what these adapters promise, not an obstacle to the fixture.
     */
    private static UUID account(SqliteFixture fixture, String login) {
        UUID id = UUID.randomUUID();
        new JdbcUserStore(fixture.jdbc())
                .save(UserAccount.local(id, login, login, "hash", AT), TenantId.STANDALONE, Set.of(Role.OBSERVER), AT);
        return id;
    }

    private static String digest(char fill) {
        return String.valueOf(fill).repeat(64);
    }
}
