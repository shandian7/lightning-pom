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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Putting an account on and off.
 *
 * <p>The two assertions that carry the slice are both about what does <em>not</em> change: a suspension that
 * also cleared the rotation flag, or a reinstatement that lifted it, would turn "come back" into "come back
 * using whatever password is on the row" — and the second is that same rule undone by a route that looks
 * like kindness. The third is the same invariant reached by a different verb: the last active owner of any
 * tenant, including one the caller cannot see, may not be suspended.
 */
class SetAccountStatusUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e1"));
    private static final TenantId ELSEWHERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final String SECRET = "argon2-mock:their-secret-1";

    @Test
    void suspendingWritesStatusAndNothingElse() {
        Users users = new Users();
        UUID admin = users.owner("suspend.admin");
        UUID peer = users.owner("suspend.peer");
        UUID person = users.member("suspend.person", Set.of(Role.OPERATOR));
        RecordingAudit audit = new RecordingAudit();

        newSet(users, audit).disable(owner(admin), person.toString(), NOW);

        assertEquals(UserAccount.Status.DISABLED, users.statusOf(person), "the account is stopped");
        assertEquals(SECRET, users.hashOf(person), "and its credential is left exactly where it was");
        assertFalse(users.requiresRotation(person), "and no flag moves either");
        assertEquals(Set.of(Role.OPERATOR), users.rolesOf(person, HOME), "and no role moves");
        assertEquals(UserAccount.Status.ACTIVE, users.statusOf(admin), "the person who acted is untouched");
        assertEquals(UserAccount.Status.ACTIVE, users.statusOf(peer), "and so is everybody else");
    }

    @Test
    void suspensionEndsEverySessionTheAccountHolds() {
        Users users = new Users();
        UUID admin = users.owner("session.admin");
        users.owner("session.peer");
        UUID person = users.member("session.person", Set.of(Role.OBSERVER));
        RecordingAudit audit = new RecordingAudit();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        String homeDigest = SessionTokens.digestOf("status-home");
        String elsewhereDigest = SessionTokens.digestOf("status-elsewhere");
        sessions.register(UUID.randomUUID(), person, HOME, homeDigest, NOW);
        sessions.register(UUID.randomUUID(), person, ELSEWHERE, elsewhereDigest, NOW);

        new SetAccountStatusUseCase(users, audit, NoTransactionUnitOfWork.INSTANCE, sessions, new Admins())
                .disable(owner(admin), person.toString(), NOW);

        assertFalse(sessions.hasRow(homeDigest), "a suspension that left a session alive would not suspend");
        assertFalse(
                sessions.hasRow(elsewhereDigest),
                "the account is global, so the eviction has to span every tenant it could stand in");
        assertTrue(
                audit.events.getFirst().detail().contains("signedOut=true"),
                audit.events.getFirst().detail());
        assertTrue(
                audit.events.getFirst().detail().contains("count=2"),
                audit.events.getFirst().detail());
    }

    @Test
    void reinstatingSomebodyDoesNotLiftWhatTheyStillOwe() {
        Users users = new Users();
        UUID admin = users.owner("reinstate.admin");
        UUID peer = users.owner("reinstate.peer");
        UUID person = users.member("reinstate.person", Set.of(Role.OPERATOR));
        users.markAwaitingRotation(person);
        SetAccountStatusUseCase set = newSet(users, new RecordingAudit());

        set.disable(owner(admin), person.toString(), NOW);
        set.enable(owner(admin), person.toString(), NOW.plusSeconds(60));

        assertEquals(UserAccount.Status.ACTIVE, users.statusOf(person), "the account works again");
        assertTrue(
                users.requiresRotation(person),
                "and it is still standing behind the gate: reinstating is not a password ceremony");
    }

    @Test
    void theLastActiveOwnerOfThisTenantCannotBeSuspended() {
        Users users = new Users();
        UUID alone = users.owner("stranded.alone");
        RecordingAudit audit = new RecordingAudit();

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> newSet(users, audit).disable(owner(alone), alone.toString(), NOW));
        assertTrue(
                refused.getMessage().contains("last active owner"),
                "the answer has to say which state it is protecting: " + refused.getMessage());
        assertEquals(
                UserAccount.Status.ACTIVE,
                users.statusOf(alone),
                "and a refusal that also wrote the status would be the lockout with an apology attached");
        assertTrue(audit.events.isEmpty(), "a refused suspension records nothing");
    }

    /**
     * The part of the invariant that a same-tenant check would miss. Status is one global column, so an
     * operator standing in tenant A reaches an account that also owns tenant B — and if the guard only looked
     * at A, B would end up with nobody able to add anyone back while the response read as though it had been
     * checked. The refusal must also not name B: which tenants a person belongs to is the list this delivery
     * only ever shows to that person.
     */
    @Test
    void suspendingAnOwnerIsRefusedBecauseOfATenantTheCallerCannotSee() {
        Users users = new Users();
        UUID admin = users.owner("blind.admin");
        UUID peer = users.owner("blind.peer");
        UUID shared = users.owner("blind.shared");
        users.grant(shared, ELSEWHERE, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> newSet(users, audit).disable(owner(admin), shared.toString(), NOW));
        assertEquals(SetAccountStatusUseCase.LAST_ACTIVE_OWNER, refused.getMessage());
        assertFalse(
                refused.getMessage().contains(ELSEWHERE.toString()),
                "and the sentence does not hand out the tenant it protected: " + refused.getMessage());
        assertEquals(UserAccount.Status.ACTIVE, users.statusOf(shared), "nothing is written: " + refused);
        assertTrue(audit.events.isEmpty(), "and nothing is recorded");
    }

    @Test
    void aSuspendedOwnerCountedAsNobodyWhenTheLastOneIsRetired() {
        Users users = new Users();
        UUID admin = users.owner("hollow.admin");
        UUID second = users.owner("hollow.second");
        UUID third = users.owner("hollow.third");
        SetAccountStatusUseCase set = newSet(users, new RecordingAudit());

        // Two of the three go, each while a peer is still active; the third cannot follow, because by then the
        // count of ACTIVE owners is one. The refusal is about who is left, not about how many rows exist.
        set.disable(owner(admin), second.toString(), NOW);
        set.disable(owner(admin), third.toString(), NOW);
        assertThrows(IllegalArgumentException.class, () -> set.disable(owner(admin), admin.toString(), NOW));
        assertEquals(
                List.of(admin),
                users.activeOwners(HOME),
                "one active owner holds the tenant, which is exactly the floor the guard defends");
    }

    @Test
    void disablingYourselfIsAllowedWhileAPeerRemains() {
        Users users = new Users();
        UUID admin = users.owner("leave.admin");
        users.owner("leave.peer");
        RecordingAudit audit = new RecordingAudit();

        newSet(users, audit).disable(owner(admin), admin.toString(), NOW);

        assertEquals(
                UserAccount.Status.DISABLED,
                users.statusOf(admin),
                "retiring your own account is a thing a person with coworkers may decide; the invariant above "
                        + "is what makes it survivable rather than the route refusing to try");
    }

    /**
     * Both directions are probed, because the two are not the same test: coming back from a suspension is a
     * real transition and must be allowed, while asking for a state the row already holds is a request that
     * changed nothing — and reporting that as success would tell an operator they stopped somebody when a peer
     * had already done it, with no chain record either way to say who.
     */
    @Test
    void aStatusThatAlreadySaysWhatYouAskIsRefusedRatherThanReportedAsChange() {
        Users users = new Users();
        UUID admin = users.owner("noop.admin");
        users.owner("noop.peer");
        UUID person = users.member("noop.person", Set.of(Role.OPERATOR));
        RecordingAudit audit = new RecordingAudit();
        SetAccountStatusUseCase set = newSet(users, audit);

        set.disable(owner(admin), person.toString(), NOW);
        IllegalArgumentException repeated = assertThrows(
                IllegalArgumentException.class,
                () -> set.disable(owner(admin), person.toString(), NOW.plusSeconds(10)));
        assertTrue(
                repeated.getMessage().contains("already disabled"),
                "the caller is entitled to be told the state is somebody else's doing: " + repeated.getMessage());

        set.enable(owner(admin), person.toString(), NOW.plusSeconds(20));
        IllegalArgumentException nonsense = assertThrows(
                IllegalArgumentException.class, () -> set.enable(owner(admin), person.toString(), NOW.plusSeconds(30)));
        assertTrue(nonsense.getMessage().contains("already active"), nonsense.getMessage());

        assertEquals(2, users.countStatusEvents(person), "two real transitions wrote, twice the same request did not");
        assertEquals(2, audit.events.size(), "and a request that changed nothing burns no chain number");
    }

    @Test
    void anOperatorMayNotSuspendOrReinstate() {
        Users users = new Users();
        UUID operator = users.member("op.status", Set.of(Role.OPERATOR));
        UUID admin = users.owner("op.status.target");

        Principal asOperator = new Principal(operator.toString(), HOME, Set.of(Role.OPERATOR));
        assertThrows(
                AuthorizationException.class,
                () -> newSet(users, new RecordingAudit()).disable(asOperator, admin.toString(), NOW));
        assertThrows(
                AuthorizationException.class,
                () -> newSet(users, new RecordingAudit()).enable(asOperator, admin.toString(), NOW));
        assertEquals(UserAccount.Status.ACTIVE, users.statusOf(admin));
    }

    @Test
    void anIdNobodyCanReachHereAnswersWithThePortsSentence() {
        Users users = new Users();
        UUID admin = users.owner("oracle.admin");
        UUID stranger = users.member("oracle.stranger", Set.of(Role.OWNER));
        users.moveToOtherTenant(stranger);
        RecordingAudit audit = new RecordingAudit();
        SetAccountStatusUseCase set = newSet(users, audit);

        IllegalArgumentException notMine =
                assertThrows(IllegalArgumentException.class, () -> set.disable(owner(admin), stranger.toString(), NOW));
        IllegalArgumentException neverWas = assertThrows(
                IllegalArgumentException.class,
                () -> set.enable(owner(admin), UUID.randomUUID().toString(), NOW));

        assertEquals(
                UserStore.NOT_IN_THIS_TENANT,
                notMine.getMessage(),
                "the same sentence the sibling reset uses — two routes, one rule, one wording");
        assertEquals(
                notMine.getMessage(),
                neverWas.getMessage(),
                "and no answer that tells the caller whether the id exists elsewhere");
        assertEquals(UserAccount.Status.ACTIVE, users.statusOf(stranger), "nothing written");
        assertTrue(audit.events.isEmpty(), "nothing recorded");
    }

    @Test
    void theEventNamesTheTransitionAndLandsWhereTheCallerStood() {
        Users users = new Users();
        UUID admin = users.owner("chain.admin");
        users.owner("chain.peer");
        UUID person = users.member("chain.person", Set.of(Role.OBSERVER));
        RecordingAudit audit = new RecordingAudit();
        TenantId elsewhere = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e3"));
        users.grant(person, elsewhere, Set.of(Role.OBSERVER));

        newSet(users, audit)
                .disable(new Principal(admin.toString(), elsewhere, Set.of(Role.OWNER)), person.toString(), NOW);

        AuditEvent event = audit.events.getFirst();
        assertEquals(
                SetAccountStatusUseCase.DISABLE_ACTION,
                event.action(),
                "a search for who suspended somebody has to be one token, not a parsed detail");
        assertEquals(elsewhere, event.tenant(), "the account is global, the chain is not");
        String text = event.target() + event.detail();
        assertTrue(
                text.contains("user/" + person) && text.contains("from=ACTIVE to=DISABLED"),
                "and the record says which account and which way it moved: " + text);
        assertTrue(
                text.contains("signedOut=false"),
                "and states the boundary in the record itself, not only in the javadoc: " + text);
    }

    /**
     * Status is a tenant-level power over a member; platform administration is a different grant system. A
     * tenant OWNER may neither suspend nor reinstate an account that administers the installation.
     */
    @Test
    void aTenantOwnerCannotChangeAPlatformAdministratorsStatus() {
        Users users = new Users();
        UUID admin = users.owner("boundary.admin");
        UUID platformAdmin = users.member("boundary.platform", Set.of(Role.OBSERVER));
        Admins admins = new Admins();
        admins.grant(platformAdmin);
        SetAccountStatusUseCase set = new SetAccountStatusUseCase(
                users, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry(), admins);

        assertThrows(AuthorizationException.class, () -> set.disable(owner(admin), platformAdmin.toString(), NOW));
        assertEquals(
                UserAccount.Status.ACTIVE,
                users.statusOf(platformAdmin),
                "the cross-boundary attempt suspended the platform administrator");
        assertThrows(
                AuthorizationException.class,
                () -> set.enable(owner(admin), platformAdmin.toString(), NOW.plusSeconds(60)));
    }

    @Test
    void aPlatformAdministratorMayChangeAPlatformAdministratorsStatus() {
        Users users = new Users();
        UUID admin = users.owner("platform.admin");
        UUID platformAdmin = users.member("platform.person", Set.of(Role.OBSERVER));
        Admins admins = new Admins();
        admins.grant(admin);
        admins.grant(platformAdmin);
        SetAccountStatusUseCase set = new SetAccountStatusUseCase(
                users, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry(), admins);

        set.disable(owner(admin), platformAdmin.toString(), NOW);

        assertEquals(UserAccount.Status.DISABLED, users.statusOf(platformAdmin));
    }

    private static SetAccountStatusUseCase newSet(Users users, RecordingAudit audit) {
        return new SetAccountStatusUseCase(
                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry(), new Admins());
    }

    private static Principal owner(UUID person) {
        return new Principal(person.toString(), HOME, Set.of(Role.OWNER));
    }

    private static final class Admins implements PlatformAdminStore {

        private final Set<UUID> ids = new HashSet<>();

        void grant(UUID id) {
            ids.add(id);
        }

        @Override
        public boolean exists(UUID userId) {
            return ids.contains(userId);
        }

        @Override
        public List<UUID> list() {
            return List.copyOf(ids);
        }

        @Override
        public void grant(UUID userId, String actor, Instant now) {
            ids.add(userId);
        }

        @Override
        public void revokeUnlessLast(UUID userId) {
            ids.remove(userId);
        }
    }

    private static final class Users implements UserStore {

        private final List<UserAccount> accounts = new ArrayList<>();
        private final Map<UUID, Map<TenantId, Set<Role>>> grants = new HashMap<>();
        private final Map<UUID, Integer> statusWrites = new HashMap<>();

        UUID owner(String login) {
            return member(login, Set.of(Role.OWNER));
        }

        UUID member(String login, Set<Role> roles) {
            UUID id = UUID.randomUUID();
            accounts.add(new UserAccount(
                    id, login, login, SECRET, UserAccount.Origin.LOCAL, UserAccount.Status.ACTIVE, false, NOW));
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(HOME, roles);
            return id;
        }

        /** Takes the person out of the caller's tenant entirely, leaving them only in the unseen one. */
        void moveToOtherTenant(UUID id) {
            grants.get(id).remove(HOME);
            grants.get(id).put(ELSEWHERE, Set.of(Role.OWNER));
        }

        void grant(UUID id, TenantId tenant, Set<Role> roles) {
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(tenant, roles);
        }

        void markAwaitingRotation(UUID id) {
            replace(id, account(id).passwordHash(), account(id).status(), true);
        }

        String hashOf(UUID id) {
            return account(id).passwordHash();
        }

        boolean requiresRotation(UUID id) {
            return account(id).passwordChangeRequired();
        }

        UserAccount.Status statusOf(UUID id) {
            return account(id).status();
        }

        int countStatusEvents(UUID id) {
            return statusWrites.getOrDefault(id, 0);
        }

        private UserAccount account(UUID id) {
            return accounts.stream()
                    .filter(existing -> existing.id().equals(id))
                    .findFirst()
                    .orElseThrow();
        }

        private void replace(UUID id, String hash, UserAccount.Status status, boolean requiresRotation) {
            for (int i = 0; i < accounts.size(); i++) {
                UserAccount existing = accounts.get(i);
                if (existing.id().equals(id)) {
                    accounts.set(
                            i,
                            new UserAccount(
                                    existing.id(),
                                    existing.loginName(),
                                    existing.displayName(),
                                    hash,
                                    existing.origin(),
                                    status,
                                    requiresRotation,
                                    existing.createdAt()));
                }
            }
        }

        /**
         * Mirrors the condition the production statement puts inside its own {@code WHERE}. The real guard is
         * tested against a real engine in {@code JdbcUserStoreTest} and against real concurrency in
         * {@code TenantMembershipOnMysqlTest}; this exists so this layer can test the one thing that is
         * decided here — what the use case does when the write refuses.
         */
        @Override
        public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
            for (Map.Entry<TenantId, Set<Role>> home :
                    grants.getOrDefault(userId, Map.of()).entrySet()) {
                if (!home.getValue().contains(Role.OWNER)) {
                    continue;
                }
                if (activeOwners(home.getKey()).stream().noneMatch(id -> !id.equals(userId))) {
                    return 0;
                }
            }
            replace(
                    userId,
                    account(userId).passwordHash(),
                    UserAccount.Status.DISABLED,
                    account(userId).passwordChangeRequired());
            statusWrites.merge(userId, 1, Integer::sum);
            return 1;
        }

        @Override
        public void reinstate(UUID userId, Instant at) {
            replace(
                    userId,
                    account(userId).passwordHash(),
                    UserAccount.Status.ACTIVE,
                    account(userId).passwordChangeRequired());
            statusWrites.merge(userId, 1, Integer::sum);
        }

        List<UUID> activeOwners(TenantId tenant) {
            return accounts.stream()
                    .filter(account -> account.status() == UserAccount.Status.ACTIVE)
                    .filter(account -> grants.getOrDefault(account.id(), Map.of())
                            .getOrDefault(tenant, Set.of())
                            .contains(Role.OWNER))
                    .map(UserAccount::id)
                    .toList();
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            accounts.add(account);
            grants.computeIfAbsent(account.id(), key -> new HashMap<>()).put(homeTenant, roles);
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            return accounts.stream()
                    .filter(account -> account.loginName().equals(loginName))
                    .findFirst();
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return accounts.stream().filter(account -> account.id().equals(id)).findFirst();
        }

        @Override
        public List<UserStore.TenantMember> membersIn(TenantId tenant) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            return grants.getOrDefault(userId, Map.of()).getOrDefault(tenant, Set.of());
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            grants.computeIfAbsent(userId, key -> new HashMap<>()).put(tenant, roles);
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            int removed = grants.getOrDefault(userId, new HashMap<>())
                    .getOrDefault(tenant, Set.of())
                    .size();
            grants.getOrDefault(userId, new HashMap<>()).remove(tenant);
            return removed;
        }

        @Override
        public List<UserStore.Membership> membershipsOf(UUID userId) {
            return grants.getOrDefault(userId, Map.of()).entrySet().stream()
                    .map(entry -> new UserStore.Membership(entry.getKey(), entry.getValue()))
                    .toList();
        }

        @Override
        public boolean hasAnyUser() {
            return !accounts.isEmpty();
        }
    }
}
