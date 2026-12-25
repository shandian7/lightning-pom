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
package com.lightningpom.identity.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The account-scoped read, checked where its two promises live: the scope cannot widen, and the walk says
 * when it stopped early.
 */
class ReadOwnAccountTrailUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000d1"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_100_000L);

    @Test
    void onlyTheReadersOwnRowsComeBack() {
        UUID me = UUID.randomUUID();
        UUID colleague = UUID.randomUUID();
        Chains audit = new Chains();
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + me, NOW, "admin-1");
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + colleague, NOW, "admin-1");
        audit.append(HOME, ChangePasswordUseCase.ACTION, AuditTargets.USER + me, NOW.plusSeconds(5), me.toString());
        ReadOwnAccountTrailUseCase.OwnTrail reading =
                useCase(audit, new Users(), 50, 500).read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertEquals(
                2, reading.events().size(), "one of the colleague's rows leaked into this answer: " + reading.events());
        assertTrue(reading.events().stream().allMatch(event -> event.action().startsWith("identity.password.")));
        assertTrue(reading.complete(), "a four-row trail should not report a capped walk");
        assertEquals(3, reading.eventsRead(), "the read counts what it looked at, not only what it kept");
    }

    @Test
    void theNewestRowComesFirst() {
        UUID me = UUID.randomUUID();
        Chains audit = new Chains();
        audit.append(HOME, ChangePasswordUseCase.ACTION, AuditTargets.USER + me, NOW, me.toString());
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + me, NOW.plusSeconds(60), "someone");

        List<ReadOwnAccountTrailUseCase.Named> events = useCase(audit, new Users(), 50, 500)
                .read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)))
                .events();

        assertEquals(
                ResetMemberPasswordUseCase.ACTION,
                events.getFirst().action(),
                "an operator scanning for what just happened reads the top of the list");
        assertEquals(2, events.size());
    }

    @Test
    void anActorThatIsKnownGetsItsDisplayName() {
        UUID admin = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        Chains audit = new Chains();
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + me, NOW, admin.toString());
        Users users = new Users();
        users.account(admin, "Ann Admin");

        ReadOwnAccountTrailUseCase.Named event = useCase(audit, users, 50, 500)
                .read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)))
                .events()
                .getFirst();

        assertEquals(admin.toString(), event.actor(), "the id stays in the answer whatever the name resolves to");
        assertEquals("Ann Admin", event.actorDisplayName());
    }

    @Test
    void anUnknownActorKeepsItsRowAndLosesItsName() {
        UUID me = UUID.randomUUID();
        UUID gone = UUID.randomUUID();
        Chains audit = new Chains();
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + me, NOW, gone.toString());

        ReadOwnAccountTrailUseCase.Named event = useCase(audit, new Users(), 50, 500)
                .read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)))
                .events()
                .getFirst();

        assertEquals(gone.toString(), event.actor());
        assertNull(
                event.actorDisplayName(),
                "an account this deployment no longer has is not a person this read may invent a name for");
    }

    /** Machine-authenticated writes put text that is not an id in the actor column; the row is still the reader's. */
    @Test
    void anActorThatIsNotAnIdIsStillAnEvent() {
        UUID me = UUID.randomUUID();
        Chains audit = new Chains();
        audit.append(HOME, "agent.enroll", AuditTargets.USER + me, NOW, "agent");

        List<ReadOwnAccountTrailUseCase.Named> events = useCase(audit, new Users(), 50, 500)
                .read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)))
                .events();

        assertEquals(1, events.size());
        assertNull(events.getFirst().actorDisplayName());
    }

    /**
     * The creation row spells its target {@code user/<login name>} (the second id space on
     * {@link AuditTargets}), so matching only {@code user/<id>} could never answer "who handed me the first
     * password" - the question the rotate card's explainer raises and leaves open.
     */
    @Test
    void theRowThatNamesWhoHandedOverTheFirstPasswordComesBack() {
        UUID admin = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        Users users = new Users();
        users.account(me, "The Reader");
        String myLogin = users.findById(me).orElseThrow().loginName();
        Chains audit = new Chains();
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + myLogin, NOW, admin.toString());
        users.account(admin, "Ann Admin");

        ReadOwnAccountTrailUseCase.Named event = useCase(audit, users, 50, 500)
                .read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)))
                .events()
                .getFirst();

        assertEquals(CreateUserUseCase.ACTION, event.action());
        assertEquals(
                admin.toString(),
                event.actor(),
                "the first-password answer is the account that created this one: " + event);
        assertEquals("Ann Admin", event.actorDisplayName());
    }

    /** The two id spaces must not become a hole: the login name matches one account, and only its own rows. */
    @Test
    void anotherAccountsFirstPasswordStaysOut() {
        UUID me = UUID.randomUUID();
        UUID colleague = UUID.randomUUID();
        Users users = new Users();
        users.account(me, "The Reader");
        users.account(colleague, "The Colleague");
        Chains audit = new Chains();
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + users.loginOf(me), NOW, "admin-1");
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + users.loginOf(colleague), NOW, "admin-1");
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + colleague, NOW, "admin-1");

        ReadOwnAccountTrailUseCase.OwnTrail reading =
                useCase(audit, users, 50, 500).read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertEquals(
                1,
                reading.events().size(),
                "creation rows are matched by exact login name, so a colleague's first-password row cannot"
                        + " ride in under the same prefix: " + reading.events());
        assertEquals(CreateUserUseCase.ACTION, reading.events().getFirst().action());
    }

    /** The second target is derived from the roster; an account the roster has lost keeps its id rows only. */
    @Test
    void aCallerTheRosterDoesNotKnowStillReadsItsIdRows() {
        UUID me = UUID.randomUUID();
        Chains audit = new Chains();
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + me, NOW, "admin-1");
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + "a-lost-login-name", NOW, "admin-1");

        ReadOwnAccountTrailUseCase.OwnTrail reading =
                useCase(audit, new Users(), 50, 500).read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertEquals(
                1,
                reading.events().size(),
                "an unresolvable login name must not break the read, only the creation row stays out: "
                        + reading.events());
        assertTrue(reading.complete());
    }

    /**
     * The action-to-space binding is symmetric, so the victim's read is closed on the same
     * collision the attacker-side test pins. A shadow account (legacy row: login name = the victim's id string)
     * writes its creation row with target {@code user/<victim id>} - the victim's id address - and a read that
     * matched id-space values on lifecycle rows would hand the victim somebody else's row.
     */
    @Test
    void theVictimDoesNotInheritTheShadowAccountsCreationRow() {
        UUID victim = UUID.randomUUID();
        UUID shadow = UUID.randomUUID();
        Users users = new Users();
        users.account(victim, "The Victim");
        users.account(shadow, "The Shadow", victim.toString());
        Chains audit = new Chains();
        // seq 1: the shadow account's creation row, spelled in the victim's id address by the collision.
        // seq 2: the victim's own creation row, spelled in the victim's login-name address.
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + victim, NOW, "admin-1");
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + users.loginOf(victim), NOW, "admin-1");

        ReadOwnAccountTrailUseCase.OwnTrail reading =
                useCase(audit, users, 50, 500).read(new Principal(victim.toString(), HOME, Set.of(Role.OPERATOR)));

        assertEquals(
                1,
                reading.events().size(),
                "the shadow account's creation row spells its target with the victim's id string - the very"
                        + " address the victim's read matches on - and must stay out of the victim's trail: "
                        + reading.events());
        assertEquals(2, reading.events().getFirst().seq(), "the row that comes back is the victim's own creation row");
    }

    /** A principal whose id is not an id gets an empty answer, not an error - the walk is still safe. */
    @Test
    void aPrincipalWhoseIdIsNotAnIdStillGetsAnAnswer() {
        Chains audit = new Chains();
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + "system", NOW, "system");

        ReadOwnAccountTrailUseCase.OwnTrail reading = useCase(audit, new Users(), 50, 500)
                .read(new Principal("deployment-bootstrap", HOME, Set.of(Role.OPERATOR)));

        assertTrue(reading.events().isEmpty());
        assertTrue(reading.complete());
        assertEquals(1, reading.eventsRead(), "the walk still counts what it looked at");
    }

    /**
     * A bare-string match across the two id spaces would let an account whose login name equals
     * another account's id read that account's rows - the owner creates such an account, it owes a password
     * change, and the exempt read answers with the victim's trail. The login-name value is bound to the two
     * lifecycle actions, so an id-space row whose target happens to spell this caller's login name stays out
     * even on that collision, while the caller's own rows (id space, and its own creation row) keep coming back.
     */
    @Test
    void anAccountNamedAfterAnotherAccountsIdReadsNothingOfThatAccount() {
        UUID me = UUID.randomUUID();
        UUID victim = UUID.randomUUID();
        Users users = new Users();
        users.account(me, "The Reader", victim.toString());
        Chains audit = new Chains();
        // The victim's rows spell user/<victim id> - the very string this caller's login name carries. The
        // reset is the row the attack wants; the creation row below belongs to an account whose login name is
        // the victim's login name, not the victim's id, and must not ride in either.
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + victim, NOW, "admin-1");
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + users.loginOf(victim), NOW, "admin-1");
        // The caller's own rows: its id-space row, and its own creation row (target = user/<its login name>).
        audit.append(HOME, ResetMemberPasswordUseCase.ACTION, AuditTargets.USER + me, NOW, "admin-1");
        audit.append(HOME, CreateUserUseCase.ACTION, AuditTargets.USER + victim.toString(), NOW, "admin-1");

        ReadOwnAccountTrailUseCase.OwnTrail reading =
                useCase(audit, users, 50, 500).read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertEquals(
                2,
                reading.events().size(),
                "only the caller's own rows come back; the victim's reset row shares the caller's login-name"
                        + " string but is not a lifecycle row: " + reading.events());
        assertEquals(
                CreateUserUseCase.ACTION,
                reading.events().getFirst().action(),
                "newest first: the caller's own creation row");
        assertEquals(ResetMemberPasswordUseCase.ACTION, reading.events().get(1).action(), "and its own reset row");
    }

    @Test
    void aCappedWalkSaysSo() {
        UUID me = UUID.randomUUID();
        Chains audit = new Chains();
        for (int index = 0; index < 10; index++) {
            audit.append(HOME, "account.note." + index, AuditTargets.USER + me, NOW.plusSeconds(index), me.toString());
        }
        Users users = new Users();
        users.account(me, "The Reader");

        ReadOwnAccountTrailUseCase.OwnTrail reading =
                useCase(audit, users, 2, 4).read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertFalse(reading.complete(), "the walk stopped at maxEvents=4 out of 10");
        assertEquals(4, reading.eventsRead());
        assertTrue(
                reading.events().size() < 10,
                "a truncated walk must not be reported as the whole trail: " + reading.events());
    }

    /**
     * The walk reads from the newest end, so a capped walk keeps the newest rows. The forward
     * walk this replaced kept the oldest ones - on a long chain the reset an operator is asking about was the
     * row most likely to be missing.
     */
    @Test
    void theWalkStartsAtTheNewestEnd() {
        UUID me = UUID.randomUUID();
        Chains audit = new Chains();
        for (int index = 0; index < 10; index++) {
            audit.append(HOME, "account.note." + index, AuditTargets.USER + me, NOW.plusSeconds(index), me.toString());
        }

        ReadOwnAccountTrailUseCase.OwnTrail reading =
                useCase(audit, new Users(), 2, 4).read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertEquals(
                List.of(10L, 9L, 8L, 7L),
                reading.events().stream()
                        .map(ReadOwnAccountTrailUseCase.Named::seq)
                        .toList(),
                "a walk stopped at maxEvents=4 must hold the four newest rows, not the four oldest: "
                        + reading.events());
    }

    /** The own-row bound is the screen's bound moved to the read: at most N own rows, and the answer says so. */
    @Test
    void theReadStopsAtItsOwnBoundAndSaysSo() {
        UUID me = UUID.randomUUID();
        Chains audit = new Chains();
        for (int index = 0; index < 10; index++) {
            audit.append(HOME, "account.note." + index, AuditTargets.USER + me, NOW.plusSeconds(index), me.toString());
        }

        ReadOwnAccountTrailUseCase.OwnTrail reading = new ReadOwnAccountTrailUseCase(audit, new Users(), 2, 500, 3)
                .read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertEquals(
                List.of(10L, 9L, 8L),
                reading.events().stream()
                        .map(ReadOwnAccountTrailUseCase.Named::seq)
                        .toList(),
                "the newest three own rows are the answer; the older seven stay out: " + reading.events());
        assertFalse(
                reading.complete(),
                "own rows older than the bound were not read, and the answer must not" + " claim they do not exist");
        assertEquals(
                4,
                reading.eventsRead(),
                "the second page was looked at in full - seq 7 counts as read even though the bound kept it out");
    }

    /**
     * The own bound filled on the chain's last page is not a truncated read: everything older was looked at,
     * so {@code complete} stays true. Checking the bound before page exhaustion would lie here.
     */
    @Test
    void theOwnBoundFilledOnTheLastPageIsStillComplete() {
        UUID me = UUID.randomUUID();
        Chains audit = new Chains();
        for (int index = 0; index < 3; index++) {
            audit.append(HOME, "account.note." + index, AuditTargets.USER + me, NOW.plusSeconds(index), me.toString());
        }

        ReadOwnAccountTrailUseCase.OwnTrail reading = new ReadOwnAccountTrailUseCase(audit, new Users(), 2, 500, 3)
                .read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertEquals(3, reading.events().size());
        assertTrue(
                reading.complete(),
                "exactly N own rows and the chain's beginning reached on the same page"
                        + " is the whole trail, not a capped one");
        assertEquals(3, reading.eventsRead());
    }

    /**
     * The walked cap still defends a chain where own rows are sparse - and since the walk reads from the newest
     * end, the unread part is the older part: an own row at the chain's oldest end is not reached, and the
     * empty answer says {@code complete=false} rather than "none".
     */
    @Test
    void aSparseChainStopsAtTheWalkedCapWithoutTheOldestRow() {
        UUID me = UUID.randomUUID();
        UUID colleague = UUID.randomUUID();
        Chains audit = new Chains();
        audit.append(HOME, "account.note.0", AuditTargets.USER + me, NOW, me.toString());
        for (int index = 1; index < 10; index++) {
            audit.append(
                    HOME,
                    "account.note." + index,
                    AuditTargets.USER + colleague,
                    NOW.plusSeconds(index),
                    colleague.toString());
        }

        ReadOwnAccountTrailUseCase.OwnTrail reading =
                useCase(audit, new Users(), 2, 4).read(new Principal(me.toString(), HOME, Set.of(Role.OPERATOR)));

        assertTrue(
                reading.events().isEmpty(),
                "the only own row sits at the chain's oldest end, beyond the walked cap: " + reading.events());
        assertFalse(
                reading.complete(),
                "an empty answer from a capped walk is not the empty answer from a" + " whole-chain walk");
        assertEquals(4, reading.eventsRead());
    }

    @Test
    void aReadingThatCannotCoverOnePageIsRefused() {
        Chains audit = new Chains();
        Users users = new Users();
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReadOwnAccountTrailUseCase(audit, users, 0, 10, 50),
                "pageSize must be positive or the loop never terminates");
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReadOwnAccountTrailUseCase(audit, users, 5, 4, 50),
                "a cap below one page would stop the walk before the first page and call that complete");
        assertThrows(
                IllegalArgumentException.class,
                () -> new ReadOwnAccountTrailUseCase(audit, users, 5, 10, 0),
                "an own-row bound below one would keep nothing and call that the newest rows");
        assertThrows(NullPointerException.class, () -> new ReadOwnAccountTrailUseCase(null, users, 5, 10, 50));
    }

    private static ReadOwnAccountTrailUseCase useCase(
            AuditRecorder audit, UserStore users, int pageSize, long maxEvents) {
        return new ReadOwnAccountTrailUseCase(audit, users, pageSize, maxEvents, 50);
    }

    private static final class Chains implements AuditRecorder {

        private final Map<TenantId, List<AuditChainEntry>> byTenant = new HashMap<>();

        void append(TenantId tenant, String action, String target, Instant at, String actor) {
            List<AuditChainEntry> chain = byTenant.computeIfAbsent(tenant, key -> new ArrayList<>());
            long seq = chain.size() + 1L;
            chain.add(new AuditChainEntry(
                    seq,
                    AuditEvent.of(tenant, actor, action, target, "detail " + seq, at),
                    "hash-" + seq,
                    "hash-" + (seq - 1)));
        }

        @Override
        public void append(AuditEvent event) {
            append(event.tenant(), event.action(), event.target(), event.occurredAt(), event.actor());
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            List<AuditChainEntry> chain = byTenant.getOrDefault(tenant, List.of());
            List<AuditChainEntry> before = new ArrayList<>();
            for (int index = chain.size() - 1; index >= 0 && before.size() < limit; index--) {
                AuditChainEntry entry = chain.get(index);
                if (entry.seq() < seq) {
                    before.add(entry);
                }
            }
            return before;
        }
    }

    private static final class Users implements UserStore {

        private final Map<UUID, UserAccount> accounts = new HashMap<>();

        UUID account(UUID id, String displayName) {
            return account(id, displayName, login(id));
        }

        /** A named login, for callers whose stored name lands in the second id space. */
        UUID account(UUID id, String displayName, String loginName) {
            accounts.put(
                    id,
                    new UserAccount(
                            id,
                            loginName,
                            displayName,
                            "argon2-mock:x",
                            UserAccount.Origin.LOCAL,
                            UserAccount.Status.ACTIVE,
                            false,
                            NOW));
            return id;
        }

        /** The login a row in the second id space would carry for this account. */
        String loginOf(UUID id) {
            return login(id);
        }

        private static String login(UUID id) {
            return "person-" + id.toString().substring(0, 8);
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return Optional.ofNullable(accounts.get(id));
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            accounts.put(account.id(), account);
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public List<UserStore.Membership> membershipsOf(UUID userId) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public List<UserStore.TenantMember> membersIn(TenantId tenant) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public void reinstate(UUID userId, Instant at) {
            throw new UnsupportedOperationException("not what this read uses");
        }

        @Override
        public boolean hasAnyUser() {
            throw new UnsupportedOperationException("not what this read uses");
        }
    }
}
