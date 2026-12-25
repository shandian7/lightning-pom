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
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Rotating the secret an administrator chose for you.
 *
 * <p>The load-bearing assertion is the boring one: the change happens against the caller's own account and
 * nothing can name another one. Everything else is policy — the current secret must be proved, the new one
 * must clear the same bar the bootstrap door enforces, and neither secret may reach the chain.
 */
class ChangePasswordUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000c1"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final String OLD = "the-first-secret-1";
    private static final String NEW = "the-second-secret-1";

    @Test
    void aProvedChangeRotatesTheCallersOwnHashAndRecordsItWithoutEitherSecret() {
        Users users = new Users();
        UUID person = users.account("rotate.me", OLD);
        RecordingAudit audit = new RecordingAudit();
        ChangePasswordUseCase change = new ChangePasswordUseCase(
                users, new TestHasher(), audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry());

        change.change(caller(person), OLD.toCharArray(), NEW.toCharArray(), null, NOW);

        assertEquals("argon2-mock:" + NEW, users.hashOf(person), "the stored hash is the new one");
        assertEquals(
                List.of(ChangePasswordUseCase.ACTION),
                audit.events.stream().map(AuditEvent::action).toList());
        String chain =
                audit.events.getFirst().target() + audit.events.getFirst().detail();
        assertTrue(chain.contains("user/" + person), "the event names whose credential moved: " + chain);
        assertFalse(
                chain.contains(OLD) || chain.contains(NEW) || chain.contains("argon2-mock"),
                "and says nothing about the secrets themselves: " + chain);
    }

    @Test
    void aSessionIsNotProofOfTheSecret() {
        Users users = new Users();
        UUID person = users.account("guess.me", OLD);
        RecordingAudit audit = new RecordingAudit();
        ChangePasswordUseCase change = new ChangePasswordUseCase(
                users, new TestHasher(), audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry());

        assertThrows(
                ChangePasswordUseCase.WrongPasswordException.class,
                () -> change.change(caller(person), "not-it-at-all".toCharArray(), NEW.toCharArray(), null, NOW));
        assertEquals("argon2-mock:" + OLD, users.hashOf(person), "a wrong current changes nothing");
        assertTrue(audit.events.isEmpty(), "and leaves nothing on the chain");
    }

    @Test
    void theNewSecretClearsTheSameBarTheFirstOneDid() {
        Users users = new Users();
        UUID person = users.account("weak.me", OLD);
        ChangePasswordUseCase change = new ChangePasswordUseCase(
                users,
                new TestHasher(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE,
                new RecordingSessionRegistry());

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> change.change(caller(person), OLD.toCharArray(), "short".toCharArray(), null, NOW));
        assertTrue(
                refused.getMessage().contains("12"),
                "the refusal names the length rule, the same number the bootstrap door uses: " + refused.getMessage());
    }

    @Test
    void anAccountWithNoLocalSecretCannotChangeOne() {
        Users users = new Users();
        UUID federated = users.external("fed.me");
        ChangePasswordUseCase change = new ChangePasswordUseCase(
                users,
                new TestHasher(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE,
                new RecordingSessionRegistry());

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> change.change(caller(federated), OLD.toCharArray(), NEW.toCharArray(), null, NOW));
        assertTrue(
                refused.getMessage().contains("OIDC"),
                "the answer has to say why there is nothing to change: " + refused.getMessage());
    }

    @Test
    void aDisabledAccountCannotRotateItsOwnWayBackIn() {
        Users users = new Users();
        UUID dormant = users.account("dormant.me", OLD, UserAccount.Status.DISABLED);
        ChangePasswordUseCase change = new ChangePasswordUseCase(
                users,
                new TestHasher(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE,
                new RecordingSessionRegistry());

        assertThrows(
                IllegalArgumentException.class,
                () -> change.change(caller(dormant), OLD.toCharArray(), NEW.toCharArray(), null, NOW));
        assertEquals(
                "argon2-mock:" + OLD,
                users.hashOf(dormant),
                "changing a password is not a way to undo somebody else's decision to disable you");
    }

    @Test
    void theChangeLandsInTheTenantTheCallerWasStandingIn() {
        Users users = new Users();
        UUID person = users.account("two.homes", OLD);
        RecordingAudit audit = new RecordingAudit();
        ChangePasswordUseCase change = new ChangePasswordUseCase(
                users, new TestHasher(), audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry());
        TenantId elsewhere = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000c2"));

        change.change(
                new Principal(person.toString(), elsewhere, Set.of(Role.OBSERVER)),
                OLD.toCharArray(),
                NEW.toCharArray(),
                null,
                NOW);

        assertEquals(
                elsewhere,
                audit.events.getFirst().tenant(),
                "the credential is global, the chain is not: the event goes where the caller was standing");
    }

    @Test
    void theBrowserThatProvedTheCurrentSecretKeepsWorkingAndEveryOtherOneDoesNot() {
        Users users = new Users();
        UUID person = users.account("two.browsers", OLD);
        RecordingAudit audit = new RecordingAudit();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        sessions.register(UUID.randomUUID(), person, HOME, "this-browser", NOW);
        sessions.register(UUID.randomUUID(), person, HOME, "the-other-one", NOW);
        ChangePasswordUseCase change =
                new ChangePasswordUseCase(users, new TestHasher(), audit, NoTransactionUnitOfWork.INSTANCE, sessions);

        change.change(caller(person), OLD.toCharArray(), NEW.toCharArray(), "this-browser", NOW);

        assertTrue(sessions.hasRow("this-browser"), "the browser making the change is not signed out");
        assertFalse(sessions.hasRow("the-other-one"), "every other session of the account ends");
        assertTrue(
                audit.events.getFirst().detail().contains("count=1"),
                "and the chain says how many ended: " + audit.events.getFirst().detail());
        assertTrue(
                audit.events.getFirst().detail().contains("signedOut=true"),
                "not the constant false it used to carry: "
                        + audit.events.getFirst().detail());
    }

    @Test
    void aCallerThatCannotNameItsOwnSessionEndsThemAll() {
        Users users = new Users();
        UUID person = users.account("no.digest", OLD);
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        sessions.register(UUID.randomUUID(), person, HOME, "one", NOW);
        sessions.register(UUID.randomUUID(), person, HOME, "two", NOW);
        ChangePasswordUseCase change = new ChangePasswordUseCase(
                users, new TestHasher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE, sessions);

        change.change(caller(person), OLD.toCharArray(), NEW.toCharArray(), null, NOW);

        assertEquals(
                List.of("revokeAll " + person),
                sessions.calls.stream()
                        .filter(call -> call.startsWith("revokeAll"))
                        .toList(),
                "no digest means no session to spare; keeping one open is the answer that cannot be taken back");
        assertFalse(sessions.hasRow("one") || sessions.hasRow("two"));
    }

    private static Principal caller(UUID person) {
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
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(HOME, Set.of(Role.OWNER));
            return id;
        }

        UUID external(String login) {
            UUID id = UUID.randomUUID();
            accounts.add(new UserAccount(
                    id, login, login, "", UserAccount.Origin.OIDC, UserAccount.Status.ACTIVE, false, NOW));
            return id;
        }

        String hashOf(UUID id) {
            return accounts.stream()
                    .filter(account -> account.id().equals(id))
                    .findFirst()
                    .orElseThrow()
                    .passwordHash();
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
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
                                    false,
                                    account.createdAt()));
                }
            }
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            accounts.add(account);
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
     * Reversible so a test can state what "the current password" has to match against; the real one is
     * deliberately unreadable, which is the point of it.
     */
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
