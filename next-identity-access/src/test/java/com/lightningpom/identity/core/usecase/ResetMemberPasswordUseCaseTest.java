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
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * An administrator handing somebody a new password.
 *
 * <p>One assertion carries the whole slice and the rest guard its edges: after a reset the account holds the
 * new hash <em>and</em> is once again required to change it. A reset that cleared the requirement would be a
 * silent downgrade of that rule — it would produce an account using a secret a third party knows and mark it
 * as settled, which is precisely the state the gate exists to prevent. The store test in
 * {@code JdbcUserStoreTest} pins the same fact against a real engine; this file pins the decisions made before
 * the write.
 */
class ResetMemberPasswordUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000d1"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final String FORGOTTEN = "the-secret-they-chose-1";
    private static final String RESCUE = "the-secret-the-admin-typed";

    @Test
    void aResetStoresTheNewHashAndAsksForRotationAgain() {
        Users users = new Users();
        UUID admin = users.account("admin.me", FORGOTTEN);
        UUID person = users.account("locked.out", FORGOTTEN);
        RecordingAudit audit = new RecordingAudit();

        newReset(users, audit).reset(owner(admin), person.toString(), RESCUE.toCharArray(), NOW);

        assertEquals("argon2-mock:" + RESCUE, users.hashOf(person), "the account gets the new secret");
        assertTrue(
                users.requiresRotation(person),
                "and is required to replace it again — a reset that settled the credential would undo that rule");
        assertFalse(users.requiresRotation(admin), "the administrator's own account is untouched");
        assertEquals(Set.of(Role.OPERATOR), users.rolesOf(person, HOME), "and the reset moves no roles");
        assertEquals(UserAccount.Status.ACTIVE, users.statusOf(person), "nor the status");
    }

    @Test
    void theChainSaysWhoActedOnWhomAndNeverTheSecret() {
        Users users = new Users();
        UUID admin = users.account("chain.admin", FORGOTTEN);
        UUID person = users.account("chain.person", FORGOTTEN);
        RecordingAudit audit = new RecordingAudit();

        newReset(users, audit).reset(owner(admin), person.toString(), RESCUE.toCharArray(), NOW);

        assertEquals(
                List.of(ResetMemberPasswordUseCase.ACTION),
                audit.events.stream().map(AuditEvent::action).toList(),
                "a reset is its own action: an operator reading the chain has to tell 'they changed it' from "
                        + "'I changed it for them'");
        AuditEvent event = audit.events.getFirst();
        String text = event.target() + event.detail();
        assertTrue(text.contains("user/" + person), "the event names whose credential moved: " + text);
        assertFalse(
                text.contains(RESCUE) || text.contains(FORGOTTEN) || text.contains("argon2-mock"),
                "and never either password: " + text);
    }

    @Test
    void theEventLandsInTheTenantTheAdministratorStoodIn() {
        Users users = new Users();
        UUID person = users.account("two.homes", FORGOTTEN);
        RecordingAudit audit = new RecordingAudit();
        TenantId elsewhere = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000d2"));
        users.grant(person, elsewhere, Set.of(Role.OBSERVER));

        // An owner of the second tenant resets the shared global account.
        newReset(users, audit)
                .reset(
                        new Principal(UUID.randomUUID().toString(), elsewhere, Set.of(Role.OWNER)),
                        person.toString(),
                        RESCUE.toCharArray(),
                        NOW);

        assertEquals(
                elsewhere,
                audit.events.getFirst().tenant(),
                "the credential is global, the chain is not: the record goes where the caller was standing");
    }

    @Test
    void anAdministratorMayNotUseThisDoorOnThemselves() {
        Users users = new Users();
        UUID admin = users.account("self.admin", FORGOTTEN);
        RecordingAudit audit = new RecordingAudit();

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> newReset(users, audit).reset(owner(admin), admin.toString(), RESCUE.toCharArray(), NOW));
        assertTrue(
                refused.getMessage().contains("/api/v1/session/password"),
                "the answer has to name the route that does belong to you: " + refused.getMessage());
        assertEquals("argon2-mock:" + FORGOTTEN, users.hashOf(admin), "and nothing is written");
        assertTrue(audit.events.isEmpty(), "or recorded");
    }

    @Test
    void anAccountOutsideTheCallersTenantAndAnUnknownIdAnswerIdentically() {
        Users users = new Users();
        UUID admin = users.account("oracle.admin", FORGOTTEN);
        TenantId elsewhere = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000d3"));
        UUID stranger = users.accountElsewhere(elsewhere);
        RecordingAudit audit = new RecordingAudit();
        ResetMemberPasswordUseCase reset = newReset(users, audit);

        IllegalArgumentException notMine = assertThrows(
                IllegalArgumentException.class,
                () -> reset.reset(owner(admin), stranger.toString(), RESCUE.toCharArray(), NOW));
        IllegalArgumentException neverWas = assertThrows(
                IllegalArgumentException.class,
                () -> reset.reset(owner(admin), UUID.randomUUID().toString(), RESCUE.toCharArray(), NOW));

        assertEquals(
                notMine.getMessage(),
                neverWas.getMessage(),
                "this write must not become an oracle for 'does this id exist somewhere I cannot see'");
        assertEquals(
                UserStore.NOT_IN_THIS_TENANT,
                notMine.getMessage(),
                "and it is the port's sentence, so the two routes that act on someone else's account cannot "
                        + "drift into two wordings of one rule");
        assertTrue(audit.events.isEmpty(), "a refused reset records nothing");
        assertFalse(users.requiresRotation(stranger), "or touches a stranger's credential");
    }

    @Test
    void anOperatorCannotHandOutPasswords() {
        Users users = new Users();
        UUID operator = users.account("op.me", FORGOTTEN);
        UUID person = users.account("their.person", FORGOTTEN);

        assertThrows(
                AuthorizationException.class,
                () -> newReset(users, new RecordingAudit())
                        .reset(
                                new Principal(operator.toString(), HOME, Set.of(Role.OPERATOR)),
                                person.toString(),
                                RESCUE.toCharArray(),
                                NOW));
        assertEquals("argon2-mock:" + FORGOTTEN, users.hashOf(person));
    }

    @Test
    void aPasswordTooWeakToGiveAwayIsRefusedWithTheLengthRule() {
        Users users = new Users();
        UUID admin = users.account("short.admin", FORGOTTEN);
        UUID person = users.account("short.person", FORGOTTEN);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> newReset(users, new RecordingAudit())
                        .reset(owner(admin), person.toString(), "short".toCharArray(), NOW));
        assertTrue(
                refused.getMessage().contains("12"),
                "the same bar the bootstrap and creation doors use, spelled the same way: " + refused.getMessage());
        assertEquals("argon2-mock:" + FORGOTTEN, users.hashOf(person), "nothing is written for a refusal");
    }

    @Test
    void anAccountFederatedFromElsewhereHasNoLocalPasswordToReset() {
        Users users = new Users();
        UUID admin = users.account("fed.admin", FORGOTTEN);
        UUID federated = users.external("fed.person");

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> newReset(users, new RecordingAudit())
                        .reset(owner(admin), federated.toString(), RESCUE.toCharArray(), NOW));
        assertTrue(
                refused.getMessage().contains("OIDC"),
                "the answer has to say why there is nothing to reset: " + refused.getMessage());
    }

    @Test
    void resettingADisabledAccountLeavesItDisabled() {
        Users users = new Users();
        UUID admin = users.account("dormant.admin", FORGOTTEN);
        UUID dormant = users.account("dormant.me", FORGOTTEN, UserAccount.Status.DISABLED);

        newReset(users, new RecordingAudit()).reset(owner(admin), dormant.toString(), RESCUE.toCharArray(), NOW);

        assertEquals(
                UserAccount.Status.DISABLED,
                users.statusOf(dormant),
                "a reset moves a credential, it does not undo somebody's decision to suspend the account");
        assertTrue(users.requiresRotation(dormant), "and the gate is set for whenever it comes back");
    }

    @Test
    void aResetEndsEverySessionTheTargetHoldsBecauseTheCredentialIsGlobal() {
        Users users = new Users();
        UUID admin = users.account("sessions.admin", FORGOTTEN);
        UUID person = users.account("sessions.person", FORGOTTEN);
        TenantId elsewhere = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000d4"));
        users.grant(person, elsewhere, Set.of(Role.OBSERVER));
        RecordingAudit audit = new RecordingAudit();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        sessions.register(UUID.randomUUID(), person, HOME, "home-browser", NOW);
        sessions.register(UUID.randomUUID(), person, elsewhere, "other-browser", NOW);

        new ResetMemberPasswordUseCase(
                        users, new TestHasher(), audit, NoTransactionUnitOfWork.INSTANCE, sessions, new Admins())
                .reset(owner(admin), person.toString(), RESCUE.toCharArray(), NOW);

        assertEquals(
                List.of("revokeAll " + person),
                sessions.calls.stream()
                        .filter(call -> call.startsWith("revokeAll"))
                        .toList(),
                "a reset hands out a secret a third party knows; no old browser may stay signed in as that account");
        assertTrue(
                audit.events.getFirst().detail().contains("count=2"),
                "the chain records how many sessions ended: "
                        + audit.events.getFirst().detail());
        assertTrue(
                audit.events.getFirst().detail().contains("signedOut=true"),
                "and no longer reports the constant false: "
                        + audit.events.getFirst().detail());
    }

    @Test
    void theRefusalOrderDoesNotLeakThroughAnErrorMessage() {
        Users users = new Users();
        UUID admin = users.account("order.admin", FORGOTTEN);
        UUID person = users.account("order.person", FORGOTTEN);

        // A malformed id is a bad request, not a reachability answer: it never reaches the store at all.
        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> newReset(users, new RecordingAudit())
                        .reset(owner(admin), "not-a-uuid", RESCUE.toCharArray(), NOW));
        assertFalse(
                refused.getMessage().contains(UserStore.NOT_IN_THIS_TENANT),
                "and says nothing about tenants: " + refused.getMessage());
    }

    /**
     * A tenant OWNER reaches every member of the tenant, and a platform administrator is often one of them.
     * Resetting that account's password would hand the tenant the credential of the person who administers the
     * installation, which no tenant role ever granted. The platform surface, where the caller is a platform
     * administrator too, keeps the route.
     */
    @Test
    void aTenantOwnerCannotResetAPlatformAdministratorsPassword() {
        Users users = new Users();
        UUID admin = users.account("boundary.admin", FORGOTTEN);
        UUID platformAdmin = users.account("boundary.platform", FORGOTTEN);
        Admins admins = new Admins();
        admins.grant(platformAdmin);
        ResetMemberPasswordUseCase reset = new ResetMemberPasswordUseCase(
                users,
                new TestHasher(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE,
                new RecordingSessionRegistry(),
                admins);

        assertThrows(
                AuthorizationException.class,
                () -> reset.reset(owner(admin), platformAdmin.toString(), RESCUE.toCharArray(), NOW));
        assertEquals(
                "argon2-mock:" + FORGOTTEN,
                users.hashOf(platformAdmin),
                "the cross-boundary attempt wrote a credential");
    }

    @Test
    void aPlatformAdministratorMayResetAPlatformAdministratorsPassword() {
        Users users = new Users();
        UUID admin = users.account("platform.admin", FORGOTTEN);
        UUID platformAdmin = users.account("platform.person", FORGOTTEN);
        Admins admins = new Admins();
        admins.grant(admin);
        admins.grant(platformAdmin);
        ResetMemberPasswordUseCase reset = new ResetMemberPasswordUseCase(
                users,
                new TestHasher(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE,
                new RecordingSessionRegistry(),
                admins);

        reset.reset(owner(admin), platformAdmin.toString(), RESCUE.toCharArray(), NOW);

        assertEquals("argon2-mock:" + RESCUE, users.hashOf(platformAdmin));
    }

    private static ResetMemberPasswordUseCase newReset(Users users, RecordingAudit audit) {
        return new ResetMemberPasswordUseCase(
                users,
                new TestHasher(),
                audit,
                NoTransactionUnitOfWork.INSTANCE,
                new RecordingSessionRegistry(),
                new Admins());
    }

    private static Principal owner(UUID person) {
        return new Principal(person.toString(), HOME, Set.of(Role.OWNER));
    }

    private static final class Users implements UserStore {

        private final List<UserAccount> accounts = new ArrayList<>();
        private final Map<UUID, Map<TenantId, Set<Role>>> grants = new HashMap<>();

        UUID account(String login, String hash) {
            return account(login, hash, UserAccount.Status.ACTIVE);
        }

        UUID account(String login, String hash, UserAccount.Status status) {
            UUID id = UUID.randomUUID();
            accounts.add(new UserAccount(
                    id, login, login, "argon2-mock:" + hash, UserAccount.Origin.LOCAL, status, false, NOW));
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(HOME, Set.of(Role.OPERATOR));
            return id;
        }

        /** An account whose only tenant is somewhere the caller is not standing. */
        UUID accountElsewhere(TenantId tenant) {
            UUID id = UUID.randomUUID();
            accounts.add(new UserAccount(
                    id,
                    "stranger." + id,
                    "Stranger",
                    "argon2-mock:" + FORGOTTEN,
                    UserAccount.Origin.LOCAL,
                    UserAccount.Status.ACTIVE,
                    false,
                    NOW));
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(tenant, Set.of(Role.OWNER));
            return id;
        }

        UUID external(String login) {
            UUID id = UUID.randomUUID();
            accounts.add(new UserAccount(
                    id, login, login, "", UserAccount.Origin.OIDC, UserAccount.Status.ACTIVE, false, NOW));
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(HOME, Set.of(Role.OBSERVER));
            return id;
        }

        void grant(UUID id, TenantId tenant, Set<Role> roles) {
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(tenant, roles);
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

        private UserAccount account(UUID id) {
            return accounts.stream()
                    .filter(existing -> existing.id().equals(id))
                    .findFirst()
                    .orElseThrow();
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            replace(userId, passwordHash, false);
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            replace(userId, passwordHash, true);
        }

        private void replace(UUID userId, String passwordHash, boolean requiresRotation) {
            for (int i = 0; i < accounts.size(); i++) {
                UserAccount account = accounts.get(i);
                if (account.id().equals(userId)) {
                    accounts.set(
                            i,
                            new UserAccount(
                                    account.id(),
                                    account.loginName(),
                                    account.displayName(),
                                    passwordHash,
                                    account.origin(),
                                    account.status(),
                                    requiresRotation,
                                    account.createdAt()));
                }
            }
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
            grants.computeIfAbsent(userId, key -> new HashMap<>())
                    .merge(
                            tenant,
                            roles,
                            (held, added) -> Stream.concat(held.stream(), added.stream())
                                    .collect(Collectors.toUnmodifiableSet()));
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
        public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public void reinstate(UUID userId, Instant at) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public boolean hasAnyUser() {
            return !accounts.isEmpty();
        }
    }

    /**
     * Reversible so a test can read back what was stored; the real hasher is deliberately unreadable, which is
     * the point of it.
     */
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

    private static final class TestHasher implements PasswordHasher {

        @Override
        public String hash(char[] password) {
            return "argon2-mock:" + new String(password);
        }

        @Override
        public boolean matches(char[] password, String encoded) {
            return hash(password).equals(encoded);
        }

        @Override
        public void burn(char[] password) {
            Arrays.fill(password, (char) 0);
        }
    }
}
