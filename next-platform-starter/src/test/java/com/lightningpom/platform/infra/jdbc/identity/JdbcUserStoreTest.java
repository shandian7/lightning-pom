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
package com.lightningpom.platform.infra.jdbc.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcUserStoreTest {

    private final Instant at = Instant.parse("2026-11-01T10:00:00Z");

    /**
     * The flag is the promise that an administrator-chosen secret is temporary, so both halves are pinned on a
     * real engine: an account created awaiting rotation reads back awaiting, and the rotation that clears the
     * hash clears the requirement in the same statement. A column nothing reads back would satisfy a Java-side
     * default forever, which is the exact shape of a migration that was never applied.
     */
    @Test
    void anAccountAwaitsRotationUntilTheFirstChangeItMakes(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotation.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.save(
                    UserAccount.localAwaitingRotation(id, "frank", "Frank", "first-secret-hash", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    at);

            assertTrue(
                    store.findByLogin("frank").orElseThrow().passwordChangeRequired(),
                    "created by somebody else, so it still owes the change");
            assertTrue(
                    store.membersIn(TenantId.STANDALONE).getFirst().passwordChangeRequired(),
                    "and the roster says so — an enforcement nobody can observe is only discoverable by"
                            + " watching someone get refused");

            store.updatePassword(id, "second-secret-hash", at.plusSeconds(60));

            UserAccount after = store.findByLogin("frank").orElseThrow();
            assertFalse(after.passwordChangeRequired(), "the rotation is what settles it");
            assertFalse(
                    store.membersIn(TenantId.STANDALONE).getFirst().passwordChangeRequired(),
                    "and the roster stops saying it, without anybody having to re-read the account row");
            assertEquals("second-secret-hash", after.passwordHash());
            assertEquals(UserAccount.Status.ACTIVE, after.status(), "and it changes nothing else about them");
        }
    }

    @Test
    void updatePasswordRewritesOneAccountAndNobodyElses(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rotate.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "$argon2id$v=19$m=1,t=1,p=1$AA$BB", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);
            store.save(
                    UserAccount.local(bob, "bob", "Bob", "$argon2id$v=19$m=1,t=1,p=1$CC$DD", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    at);

            store.updatePassword(alice, "$argon2id$v=19$m=1,t=1,p=1$EE$FF", at.plusSeconds(60));

            assertEquals(
                    "$argon2id$v=19$m=1,t=1,p=1$EE$FF",
                    store.findByLogin("alice").orElseThrow().passwordHash());
            assertEquals(
                    "$argon2id$v=19$m=1,t=1,p=1$CC$DD",
                    store.findByLogin("bob").orElseThrow().passwordHash(),
                    "a rotation names one id; a statement that could not say whose hash it wrote is not one");
            assertEquals(
                    Set.of(Role.OWNER), store.rolesOf(alice, TenantId.STANDALONE), "and the membership is left alone");
        }
    }

    /**
     * The mirror statement, pinned on a real engine for the one fact that lets this survive a rescue:
     * an administrator-chosen secret arrives <em>marked as owing a change</em>. Both halves are read back — the
     * account row and the roster projection — because the flag is only a policy while somebody can observe it,
     * and because the roster is what an owner actually looks at.
     */
    @Test
    void anAdministratorChosenSecretArrivesOwingAChangeAgain(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("admin-reset.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.save(
                    UserAccount.localAwaitingRotation(id, "frank", "Frank", "first-secret-hash", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    at);
            store.updatePassword(id, "second-secret-hash", at.plusSeconds(60));
            assertFalse(
                    store.findByLogin("frank").orElseThrow().passwordChangeRequired(),
                    "settled by the rotation, so the reset below has something to un-settle");

            store.updatePasswordRequiringRotation(id, "third-secret-hash", at.plusSeconds(120));

            UserAccount after = store.findByLogin("frank").orElseThrow();
            assertEquals("third-secret-hash", after.passwordHash());
            assertTrue(
                    after.passwordChangeRequired(),
                    "a secret somebody else typed is not an answered question, and the write that stores it "
                            + "has to ask it again");
            assertTrue(
                    store.membersIn(TenantId.STANDALONE).getFirst().passwordChangeRequired(),
                    "and the roster says so, on the same read the owner uses to decide who to reset");
            assertEquals(UserAccount.Status.ACTIVE, after.status(), "it moves the credential and nothing else");
            assertEquals(Set.of(Role.OPERATOR), store.rolesOf(id, TenantId.STANDALONE), "or the roles");
        }
    }

    /**
     * The narrow half of that storage contract: a status write that also touched the credential or the
     * rotation flag would be invisible in the Java model (both are separate columns) and visible only here.
     * Suspension also does not delete membership rows, which is why the guard in the next test has to be about
     * who can still sign in rather than about how many rows exist.
     */
    @Test
    void aSuspensionWritesTheStatusAndNothingElse(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("status.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "$argon2id$v=19$m=1,t=1,p=1$AA$BB", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);
            store.save(
                    UserAccount.localAwaitingRotation(bob, "bob", "Bob", "$argon2id$v=19$m=1,t=1,p=1$CC$DD", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);

            assertEquals(
                    1,
                    store.suspendUnlessLastActiveOwner(alice, at.plusSeconds(60)),
                    "two active owners, so suspending one is allowed and reports that it wrote");

            UserAccount after = store.findByLogin("alice").orElseThrow();
            assertEquals(UserAccount.Status.DISABLED, after.status());
            assertEquals(
                    "$argon2id$v=19$m=1,t=1,p=1$AA$BB",
                    after.passwordHash(),
                    "a suspension that also rewrote the credential would be a password reset in disguise");
            assertFalse(after.passwordChangeRequired(), "and the flag is left alone too");
            assertTrue(
                    store.findByLogin("bob").orElseThrow().passwordChangeRequired(),
                    "bob, who still owes a rotation, is not swept into anybody else's status write");
            assertEquals(
                    Set.of(Role.OWNER),
                    store.rolesOf(alice, TenantId.STANDALONE),
                    "while the membership rows all stay — that is what makes the next test necessary");

            store.reinstate(alice, at.plusSeconds(120));
            assertEquals(
                    UserAccount.Status.ACTIVE,
                    store.findByLogin("alice").orElseThrow().status(),
                    "and putting them back moves the status column and nothing else");
            assertFalse(
                    store.findByLogin("alice").orElseThrow().passwordChangeRequired(),
                    "still not owed, because reinstating is not a credential decision either way");
        }
    }

    /**
     * The invariant, enforced by the statement rather than by a read. This is the place it is really proved:
     * the use case only reacts to a row count, so anything it decides can be tested against a fake, while
     * <b>whether a suspension is allowed is a question only the engine can answer</b> — the delivery's snapshot
     * behaviour under concurrency is what made a read-based guard fail across tenants in
     * {@code TenantMembershipOnMysqlTest}, measured rather than reasoned about.
     *
     * <p>The two-tenant half is the case that broke. A caller who can see only tenant A must still be refused
     * when the account also owns tenant B and is the last owner there, because status is one global column.
     */
    @Test
    void aSuspensionThatWouldStrandATenantWritesNothing(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("strand.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            TenantId elsewhere = new TenantId(UUID.randomUUID());
            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "hash-a", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);
            store.save(UserAccount.local(bob, "bob", "Bob", "hash-b", at), TenantId.STANDALONE, Set.of(Role.OWNER), at);

            assertEquals(1, store.suspendUnlessLastActiveOwner(alice, at.plusSeconds(60)));
            assertEquals(
                    0,
                    store.suspendUnlessLastActiveOwner(bob, at.plusSeconds(90)),
                    "bob is the last one who can sign in, so suspending them has to be refused");
            assertEquals(
                    UserAccount.Status.ACTIVE,
                    store.findByLogin("bob").orElseThrow().status(),
                    "a refusal must not have written anything on the way to saying no");
            assertEquals(
                    1,
                    store.membersIn(TenantId.STANDALONE).stream()
                            .filter(member ->
                                    member.roles().contains(Role.OWNER) && member.status() == UserAccount.Status.ACTIVE)
                            .count(),
                    "both owner rows are still in the table, but only one of the two people can still sign in —"
                            + " and that is the difference a guard counting rows would have missed");

            store.reinstate(alice, at.plusSeconds(120));
            assertEquals(
                    1,
                    store.suspendUnlessLastActiveOwner(bob, at.plusSeconds(150)),
                    "put alice back and the same request against bob is allowed — the refusal was about who "
                            + "is left, not about bob");
        }
    }

    /**
     * The measurement that turned a documented caveat into a defect: standing in one tenant, an operator reaches
     * a global account that is also the last owner of a tenant they cannot see. Refusing only for the caller's
     * own tenant would strand the other one, so the condition inside the write ranges over every tenant the
     * account owns.
     */
    @Test
    void aSuspensionIsRefusedBecauseOfATenantTheCallerCannotSee(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("unseen.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            TenantId elsewhere = new TenantId(UUID.randomUUID());
            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            UUID outsider = UUID.randomUUID();
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "hash-a", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);
            store.save(
                    UserAccount.local(bob, "bob", "Bob", "hash-b", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER, Role.OBSERVER),
                    at);
            // Bob alone owns the other tenant; alice has nothing to do with it and cannot even list it.
            store.addMembership(bob, elsewhere, Set.of(Role.OWNER), at);
            store.save(
                    UserAccount.local(outsider, "outsider", "Outsider", "hash-c", at),
                    elsewhere,
                    Set.of(Role.OBSERVER),
                    at);

            assertTrue(
                    store.rolesOf(alice, elsewhere).isEmpty(),
                    "the premise: alice is not a member of that tenant at all");
            assertEquals(
                    0,
                    store.suspendUnlessLastActiveOwner(bob, at.plusSeconds(60)),
                    "and still, suspending bob is refused because of it — status is one global column, so the "
                            + "reach is per tenant while the consequence is not");
            assertEquals(
                    UserAccount.Status.ACTIVE,
                    store.findByLogin("bob").orElseThrow().status());

            store.addMembership(alice, elsewhere, Set.of(Role.OWNER), at);
            assertEquals(
                    1,
                    store.suspendUnlessLastActiveOwner(bob, at.plusSeconds(90)),
                    "give that tenant a second owner and the same call goes through: the guard moved, not bob");
        }
    }

    @Test
    void membersInFoldsRolesPerMemberAndStaysInsideTheAskedTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("members.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            TenantId elsewhere = new TenantId(UUID.randomUUID());

            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "$argon2id$v=19$m=1,t=1,p=1$AA$BB", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);
            store.save(
                    UserAccount.local(bob, "bob", "Bob", "$argon2id$v=19$m=1,t=1,p=1$CC$DD", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    at);
            store.addMembership(bob, TenantId.STANDALONE, Set.of(Role.OPERATOR), at);
            store.addMembership(bob, elsewhere, Set.of(Role.OWNER), at);

            List<UserStore.TenantMember> members = store.membersIn(TenantId.STANDALONE);

            assertEquals(
                    List.of("alice", "bob"),
                    members.stream().map(UserStore.TenantMember::loginName).toList(),
                    "ordered by login name by the statement, not by a map's mood");
            assertEquals(2, members.size(), "one row per member, not one per role");
            assertEquals(
                    Set.of(Role.OBSERVER, Role.OPERATOR),
                    members.get(1).roles(),
                    "the roles held in the asked tenant, folded together");
            assertEquals(
                    List.of("bob"),
                    store.membersIn(elsewhere).stream()
                            .map(UserStore.TenantMember::loginName)
                            .toList(),
                    "and the same person reads differently in the other tenant, because membership is per tenant");
            assertFalse(
                    members.toString().contains("argon2id"),
                    "the projection has no column to put a hash in: " + members);
        }
    }

    /**
     * The two batch reads a list-serving caller uses instead of one query per row: accounts by id in one
     * {@code IN}, and which of those ids still hold a role in one tenant in another. An id whose account row is
     * gone is absent from the accounts answer rather than an error, a role in a different tenant is not
     * membership here, and neither read has a query to make when it is asked about nobody.
     */
    @Test
    void theBatchReadsAnswerForTheWholeSetAndStayInsideTheTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("batch-reads.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            TenantId elsewhere = new TenantId(UUID.randomUUID());
            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            UUID carol = UUID.randomUUID();
            UUID absent = UUID.randomUUID();
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "hash-a", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);
            store.save(
                    UserAccount.local(bob, "bob", "Bob", "hash-b", at), TenantId.STANDALONE, Set.of(Role.OBSERVER), at);
            store.addMembership(bob, TenantId.STANDALONE, Set.of(Role.OPERATOR), at);
            store.save(UserAccount.local(carol, "carol", "Carol", "hash-c", at), elsewhere, Set.of(Role.OWNER), at);

            Map<UUID, UserAccount> accounts = store.findByIds(List.of(alice, bob, carol, absent));

            assertEquals(
                    Set.of(alice, bob, carol),
                    accounts.keySet(),
                    "an id whose account row is gone is absent, not an error or a placeholder row");
            assertEquals("Alice", accounts.get(alice).displayName());
            assertEquals(
                    "Carol",
                    accounts.get(carol).displayName(),
                    "accounts are global: the id read from another tenant's chain still names its person");

            assertEquals(
                    Set.of(alice, bob),
                    store.membersAmong(TenantId.STANDALONE, List.of(alice, bob, carol, absent)),
                    "membership is the named tenant's rows: carol's role is elsewhere and the absent id is nobody");
            assertEquals(
                    Set.of(carol),
                    store.membersAmong(elsewhere, List.of(alice, bob, carol)),
                    "and the same question in the other tenant answers with the other tenant's member");

            assertTrue(store.findByIds(List.of()).isEmpty(), "nobody asked about is an empty read, not a query");
            assertTrue(store.membersAmong(TenantId.STANDALONE, List.of()).isEmpty());
        }
    }

    @Test
    void aLocalUserAndItsHomeTenantRoleRoundTrip(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("users.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID id = UUID.randomUUID();

            assertFalse(store.hasAnyUser(), "the table starts empty");
            store.save(
                    UserAccount.local(id, "alice", "Alice", "$argon2id$v=19$m=1,t=1,p=1$AA$BB", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);

            UserAccount read = store.findByLogin("alice").orElseThrow();
            assertEquals(id, read.id());
            assertEquals("Alice", read.displayName());
            assertTrue(read.hasLocalSecret());
            assertEquals(Set.of(Role.OWNER), store.rolesOf(id, TenantId.STANDALONE));
            assertTrue(store.findById(id).isPresent());
            assertTrue(store.hasAnyUser());
        }
    }

    @Test
    void loginNamesAreGloballyUnique(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("users.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            store.save(
                    UserAccount.local(UUID.randomUUID(), "bob", "Bob", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    at);

            assertThrows(
                    LoginNameAlreadyTakenException.class,
                    () -> store.save(
                            UserAccount.local(UUID.randomUUID(), "bob", "Other Bob", "h", at),
                            new TenantId(UUID.randomUUID()),
                            Set.of(Role.OWNER),
                            at));
        }
    }

    @Test
    void removingRolesLeavesTheOthersAndDoesNotCrossTenants(@TempDir Path dir) {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        UUID id = UUID.randomUUID();
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("users.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            store.save(
                    UserAccount.local(id, "carol", "Carol", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER, Role.OPERATOR),
                    at);
            store.addMembership(id, elsewhere, Set.of(Role.OWNER), at);

            assertEquals(
                    1,
                    store.removeRolesUnlessLastOwner(id, TenantId.STANDALONE, Set.of(Role.OPERATOR), at),
                    "an owner shedding a non-owner role is not the guarded case, so the row goes");

            assertEquals(
                    Set.of(Role.OWNER),
                    store.rolesOf(id, TenantId.STANDALONE),
                    "one named role goes, the unnamed one stays");
            assertEquals(
                    Set.of(Role.OWNER),
                    store.rolesOf(id, elsewhere),
                    "the delete is keyed on the tenant, so another tenant's row is not reachable from here");
        }
    }

    /**
     * What the guard counts is <em>people in the tenant being revoked from</em>: a person holding OWNER and
     * OPERATOR is one member, and an owner in some other tenant is nobody's protection here. The roster is the
     * instrument because the statement no longer answers "how many" — the count method it used to rest on is
     * gone from the port, and this proves the same two facts about the guard directly.
     */
    @Test
    void theGuardCountsPeopleInTheTenantBeingRevokedFrom(@TempDir Path dir) {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID visitor = UUID.randomUUID();
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("users.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            store.save(
                    UserAccount.local(first, "dora", "Dora", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER, Role.OPERATOR),
                    at);
            store.save(
                    UserAccount.local(second, "eli", "Eli", "h", at), TenantId.STANDALONE, Set.of(Role.OBSERVER), at);
            store.addMembership(second, elsewhere, Set.of(Role.OWNER), at);
            store.save(UserAccount.local(visitor, "fay", "Fay", "h", at), elsewhere, Set.of(Role.OWNER), at);

            assertEquals(
                    2,
                    store.membersIn(TenantId.STANDALONE).size(),
                    "two roles on one person are still one member of the tenant");
            assertEquals(
                    Set.of(Role.OWNER, Role.OPERATOR),
                    store.membersIn(TenantId.STANDALONE).getFirst().roles(),
                    "and the roster says which roles that one member holds, folded into one row");
            assertEquals(
                    2,
                    store.membersIn(elsewhere).stream()
                            .filter(member -> member.roles().contains(Role.OWNER))
                            .count(),
                    "and the same question is scoped to the tenant it was asked about");

            // The condition moved here from the use case: the store refuses to write the row away at all,
            // so no caller — including one that skipped the use case — can strand the tenant.
            assertEquals(
                    0,
                    store.removeRolesUnlessLastOwner(first, TenantId.STANDALONE, Set.of(Role.OWNER), at),
                    "the last owner of this tenant cannot be revoked by the statement either — and `second`"
                            + " is an owner of a different tenant, so the refusal is the guard reading the"
                            + " tenant it was asked about rather than any tenant the person touches");
            assertEquals(
                    Set.of(Role.OWNER, Role.OPERATOR),
                    store.rolesOf(first, TenantId.STANDALONE),
                    "nothing else was removed on the way to saying no");
        }
    }

    /**
     * All-or-nothing, which is what makes a zero-row answer mean one thing: a revoke naming both the guarded
     * role and an unguarded one must not have taken the unguarded one already. Half-applying it would leave the
     * tenant stranded <em>and</em> the operator told the request failed.
     */
    @Test
    void aRevokeOfOwnerPlusAnotherRoleRemovesNothingWhenTheOwnerIsTheLast(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("atomic.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID only = UUID.randomUUID();
            store.save(
                    UserAccount.local(only, "solo", "Solo", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER, Role.OBSERVER),
                    at);

            assertEquals(
                    0,
                    store.removeRolesUnlessLastOwner(only, TenantId.STANDALONE, Set.of(Role.OWNER, Role.OBSERVER), at));
            assertEquals(
                    Set.of(Role.OWNER, Role.OBSERVER),
                    store.rolesOf(only, TenantId.STANDALONE),
                    "the observer role survives a refusal that was about the owner role");

            // An OWNER row for an id with no account is not a successor: it cannot sign in, so trusting it
            // would strand the tenant while the count read as if it had found protection. V44 refuses such a
            // row on every connection, so the corrupted state this guard is written for (a membership written
            // before the key existed, or by somebody editing the database) is built by dropping its trigger on
            // this fixture - the guard still has to read the row it can never be handed in a healthy install.
            fixture.jdbc().execute("DROP TRIGGER trg_app_membership_user_insert");
            store.addMembership(UUID.randomUUID(), TenantId.STANDALONE, Set.of(Role.OWNER), at);
            assertEquals(
                    0,
                    store.removeRolesUnlessLastOwner(
                            only, TenantId.STANDALONE, Set.of(Role.OWNER, Role.OBSERVER), at.plusSeconds(15)),
                    "a dangling role row does not unlock the guard");

            // A real second owner — an account, not only a membership row — because the guard counts people who
            // can sign in, and a role row pointing at no `app_user` row protects nobody.
            store.save(
                    UserAccount.local(UUID.fromString("00000000-0000-0000-0000-00000000000e"), "ned", "Ned", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    at);
            // A second owner exists now, so the very same request is allowed and removes both rows.
            assertEquals(
                    2,
                    store.removeRolesUnlessLastOwner(
                            only, TenantId.STANDALONE, Set.of(Role.OWNER, Role.OBSERVER), at.plusSeconds(30)));
            assertEquals(Set.of(), store.rolesOf(only, TenantId.STANDALONE));
            assertEquals(
                    Set.of(Role.OWNER),
                    store.rolesOf(UUID.fromString("00000000-0000-0000-0000-00000000000e"), TenantId.STANDALONE),
                    "the successor is untouched, which is the only reason this request went through");
        }
    }

    /**
     * The other direction of the same rule: a peer that has been suspended stops protecting the tenant the
     * moment its status changes, so the guard reads the status and not only the existence of a role row. This
     * is the pairing this makes reachable — an operator can now suspend first and then try to revoke the
     * one owner who is left, which is exactly the sequence that must not succeed.
     */
    @Test
    void aSuspendedPeerStopsBeingASuccessor(@TempDir Path dir) {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("suspended-peer.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID keeper = UUID.randomUUID();
            UUID peer = UUID.randomUUID();
            store.save(UserAccount.local(keeper, "gwen", "Gwen", "h", at), elsewhere, Set.of(Role.OWNER), at);
            store.save(UserAccount.local(peer, "hugo", "Hugo", "h", at), elsewhere, Set.of(Role.OWNER), at);

            assertEquals(
                    1,
                    store.suspendUnlessLastActiveOwner(peer, at),
                    "with two active owners, either one may be suspended");
            assertEquals(
                    0,
                    store.removeRolesUnlessLastOwner(keeper, elsewhere, Set.of(Role.OWNER), at.plusSeconds(45)),
                    "the disabled peer is not a successor — that is the whole invariant");
            assertEquals(
                    Set.of(Role.OWNER),
                    store.rolesOf(keeper, elsewhere),
                    "and the refusal removed nothing on its way out");

            store.reinstate(peer, at.plusSeconds(50));
            assertEquals(
                    1,
                    store.removeRolesUnlessLastOwner(keeper, elsewhere, Set.of(Role.OWNER), at.plusSeconds(60)),
                    "the very same request goes through once the peer can sign in again");
        }
    }

    @Test
    void aRoleInOneTenantIsNotARoleInAnother(@TempDir Path dir) {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("users.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.save(UserAccount.local(id, "carol", "Carol", "h", at), TenantId.STANDALONE, Set.of(Role.OWNER), at);

            assertEquals(Set.of(Role.OWNER), store.rolesOf(id, TenantId.STANDALONE));
            assertEquals(Set.of(), store.rolesOf(id, elsewhere));
        }
    }

    /**
     * Membership is one row per role, not one row per person per tenant: a promotion to OWNER must not
     * erase the OPERATOR grant that came before it, and a key without role in it would refuse the
     * second insert.
     */
    @Test
    void onePersonCanHoldSeveralRolesInALoneTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("users.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID id = UUID.randomUUID();

            store.save(
                    UserAccount.local(id, "gina", "Gina", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER, Role.OPERATOR),
                    at);

            assertEquals(Set.of(Role.OWNER, Role.OPERATOR), store.rolesOf(id, TenantId.STANDALONE));
            assertEquals(2, fixture.jdbc().queryForObject("SELECT COUNT(*) FROM app_membership", Integer.class));
        }
    }

    @Test
    void anExternallyFederatedUserNeedsNoLocalSecret(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("users.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.save(
                    new UserAccount(
                            id, "dave", "Dave", null, UserAccount.Origin.OIDC, UserAccount.Status.ACTIVE, false, at),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    at);

            UserAccount read = store.findByLogin("dave").orElseThrow();
            assertFalse(read.hasLocalSecret());
            assertEquals(UserAccount.Origin.OIDC, read.origin());
            assertEquals(Set.of(Role.OBSERVER), store.rolesOf(id, TenantId.STANDALONE));
        }
    }

    @Test
    void aDisabledUserStillReadsBackAsDisabled(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("users.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID id = UUID.randomUUID();
            store.save(
                    new UserAccount(
                            id, "erin", "Erin", "h", UserAccount.Origin.LOCAL, UserAccount.Status.DISABLED, false, at),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    at);

            assertFalse(store.findByLogin("erin").orElseThrow().isActive());
        }
    }

    @Test
    void aMemberPageCutsOnDistinctMembersAndKeepsEveryRoleOfThatMember(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("members-page.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID alice = UUID.randomUUID();
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR, Role.OBSERVER),
                    at);
            store.save(
                    UserAccount.local(UUID.randomUUID(), "bob", "Bob", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    at);
            store.save(
                    UserAccount.local(UUID.randomUUID(), "carol", "Carol", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    at);

            PageResult<UserStore.TenantMember> first =
                    store.pageMembersIn(TenantId.STANDALONE, ResolvedScope.all(), "caller", new PageRequest(1, 2));
            assertEquals(3, first.total(), "the total counts people, not role rows");
            assertEquals(2, first.pages());
            assertEquals(
                    List.of("alice", "bob"),
                    first.records().stream()
                            .map(UserStore.TenantMember::loginName)
                            .toList());
            assertEquals(
                    Set.of(Role.OPERATOR, Role.OBSERVER),
                    first.records().getFirst().roles(),
                    "a person's roles are never split across pages");

            PageResult<UserStore.TenantMember> second =
                    store.pageMembersIn(TenantId.STANDALONE, ResolvedScope.all(), "caller", new PageRequest(2, 2));
            assertEquals(3, second.total());
            assertEquals(
                    List.of("carol"),
                    second.records().stream()
                            .map(UserStore.TenantMember::loginName)
                            .toList());
        }
    }

    @Test
    void aSelfScopePagesOnlyTheCallersOwnMembership(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("members-self.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID alice = UUID.randomUUID();
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    at);
            store.save(
                    UserAccount.local(UUID.randomUUID(), "bob", "Bob", "h", at),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    at);

            PageResult<UserStore.TenantMember> page = store.pageMembersIn(
                    TenantId.STANDALONE, ResolvedScope.empty().withSelf(), alice.toString(), new PageRequest(1, 20));

            assertEquals(1, page.total(), "SELF is the caller's own row, not the whole roster");
            assertEquals(alice, page.records().getFirst().userId());
        }
    }

    @Test
    void aMembershipPageCutsOnDistinctTenants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("memberships-page.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID alice = UUID.randomUUID();
            TenantId first = new TenantId(UUID.fromString("00000000-0000-0000-0000-00000000000a"));
            TenantId second = new TenantId(UUID.fromString("00000000-0000-0000-0000-00000000000b"));
            store.save(
                    UserAccount.local(alice, "alice", "Alice", "h", at), first, Set.of(Role.OPERATOR, Role.OWNER), at);
            store.addMembership(alice, second, Set.of(Role.OBSERVER), at);

            PageResult<UserStore.Membership> page = store.pageMembershipsOf(alice, new PageRequest(1, 1), "");

            assertEquals(2, page.total(), "one row per tenant, not per role");
            assertEquals(first, page.records().getFirst().tenant());
            assertEquals(
                    Set.of(Role.OPERATOR, Role.OWNER), page.records().getFirst().roles());
        }
    }

    @Test
    void aMembershipPageFiltersOnTenantNameAndEscapesWildcards(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("memberships-filter.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID alice = UUID.randomUUID();
            TenantId acme = new TenantId(UUID.fromString("00000000-0000-0000-0000-00000000000a"));
            TenantId other = new TenantId(UUID.fromString("00000000-0000-0000-0000-00000000000b"));
            store.save(UserAccount.local(alice, "alice", "Alice", "h", at), acme, Set.of(Role.OPERATOR), at);
            store.addMembership(alice, other, Set.of(Role.OBSERVER), at);
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                            acme.toString(),
                            "Acme %prod",
                            at.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                            other.toString(),
                            "Other",
                            at.toEpochMilli());

            PageResult<UserStore.Membership> hit = store.pageMembershipsOf(alice, new PageRequest(1, 20), "acme");
            assertEquals(1, hit.total(), "the name matches case-insensitively and narrows the page");
            assertEquals(acme, hit.records().getFirst().tenant());

            PageResult<UserStore.Membership> literal = store.pageMembershipsOf(alice, new PageRequest(1, 20), "%prod");
            assertEquals(1, literal.total(), "a wildcard in the term is text to match, not a pattern");

            PageResult<UserStore.Membership> loneWildcard = store.pageMembershipsOf(alice, new PageRequest(1, 20), "_");
            assertEquals(0, loneWildcard.total(), "no tenant name contains an underscore");
        }
    }

    @Test
    void aMembershipWriteBumpsThePairVersion(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("membership-version.db"))) {
            JdbcUserStore store = new JdbcUserStore(fixture.jdbc());
            UUID alice = UUID.randomUUID();
            TenantId first = new TenantId(UUID.fromString("00000000-0000-0000-0000-00000000000a"));
            store.save(UserAccount.local(alice, "alice", "Alice", "h", at), first, Set.of(Role.OPERATOR), at);
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                                    + " VALUES (?, ?, ?)",
                            first.toString(),
                            alice.toString(),
                            at.toEpochMilli());

            store.bumpPermissionVersion(first, alice);
            assertEquals(
                    1L,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT version FROM tenant_member_rbac WHERE tenant_id = ? AND user_id = ?",
                                    Long.class,
                                    first.toString(),
                                    alice.toString()));
        }
    }
}
