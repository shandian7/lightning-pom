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
package com.lightningpom.identity.core.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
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
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The bootstrap is the one write path that has no caller to authorize, so everything that protects it
 * is a precondition: an empty user table, a long enough secret and a plain login name. Each of those
 * is asserted together with "nothing was written", because a rejected bootstrap that still leaves a
 * half-made account behind would be worse than no bootstrap at all.
 */
class BootstrapAdminAccountTest {

    private static final char[] GOOD_SECRET = "correct-horse-battery".toCharArray();

    private final Instant at = Instant.parse("2026-11-02T08:00:00Z");
    private final InMemoryUsers users = new InMemoryUsers();
    private final RecordingHasher hasher = new RecordingHasher();
    private final RecordingAudit audit = new RecordingAudit();
    private final BootstrapAdminAccount bootstrap =
            new BootstrapAdminAccount(users, hasher, audit, NoTransactionUnitOfWork.INSTANCE);

    @Test
    void anEmptyDeploymentGainsOneOwnerAndAnAuditRecord() {
        BootstrapAdminAccount.Outcome outcome = bootstrap.run("admin", GOOD_SECRET, TenantId.STANDALONE, at);

        assertEquals(BootstrapAdminAccount.Outcome.CREATED, outcome);
        assertEquals(1, users.saved.size());
        SavedAdmin admin = users.saved.getFirst();
        assertEquals("admin", admin.account().loginName());
        assertEquals(TenantId.STANDALONE, admin.tenant());
        assertEquals(Set.of(Role.OWNER), admin.roles());
        assertEquals(UserAccount.Origin.LOCAL, admin.account().origin());
        assertTrue(admin.account().hasLocalSecret());
        assertFalse(admin.account().passwordChangeRequired(), "an operator-chosen secret is settled");
        assertEquals(1, hasher.calls);

        assertEquals(1, audit.events.size());
        assertEquals(BootstrapAdminAccount.ACTION, audit.events.getFirst().action());
        assertEquals("system", audit.events.getFirst().actor());
        assertEquals(TenantId.STANDALONE, audit.events.getFirst().tenant());
    }

    @Test
    void aPublishedDefaultCanRequireItsReplacementOnTheFirstSignIn() {
        BootstrapAdminAccount.Outcome outcome = bootstrap.run("admin", GOOD_SECRET, TenantId.STANDALONE, at, true);

        assertEquals(BootstrapAdminAccount.Outcome.CREATED, outcome);
        assertTrue(
                users.saved.getFirst().account().passwordChangeRequired(),
                "a deployment that ships a known password must make the first sign-in replace it");
    }

    /**
     * Two instances of the cluster delivery start against one database with the same configured login. Both
     * read "no accounts yet", one writes, and the other used to die at startup with
     * {@code LoginNameAlreadyTakenException} - which is what this experiment found on two real JVMs on
     * 2026-11-07. The write's own refusal is now an answer, not a crash: an operator login exists, which is
     * the invariant the bootstrap was ever after.
     *
     * <p>The audit line is the other half of the claim. Nothing is appended here, because the loser's
     * transaction rolls its event back with its row: the chain records exactly one bootstrap, from whichever
     * node won, rather than two operators being created by two nodes that each believe they did it.
     */
    @Test
    void losingTheBootstrapRaceToAnotherInstanceIsNotAFailureToStart() {
        users.anotherInstanceAlreadyWon = true;

        BootstrapAdminAccount.Outcome outcome = bootstrap.run("admin", GOOD_SECRET, TenantId.STANDALONE, at);

        assertEquals(
                BootstrapAdminAccount.Outcome.SKIPPED_ACCOUNT_NAME_TAKEN,
                outcome,
                "the loser of a simultaneous bootstrap was answered by an exception, which stops the node");
        assertEquals(0, users.saved.size());
    }

    /**
     * The other half of the same accident, with its own name: the loser's audit event goes back with its row,
     * so the chain holds exactly one bootstrap. Two events would say two operator accounts were created by two
     * nodes that each believe they did it - which is the shape the two-JVM run on 2026-11-07 read from the
     * engine as well (`identity.bootstrap` appeared once, with both nodes configured to bootstrap).
     */
    @Test
    void theLoserOfTheBootstrapRaceWritesNoChainEvent() {
        users.anotherInstanceAlreadyWon = true;

        bootstrap.run("admin", GOOD_SECRET, TenantId.STANDALONE, at);

        assertEquals(0, audit.events.size(), "the losing node logged a bootstrap it did not perform");
    }

    @Test
    void aDeploymentThatAlreadyHasAnyoneIsLeftAlone() {
        users.saved.add(new SavedAdmin(
                UserAccount.local(UUID.randomUUID(), "admin", "admin", "h", at),
                TenantId.STANDALONE,
                Set.of(Role.OWNER)));

        BootstrapAdminAccount.Outcome outcome = bootstrap.run("second", GOOD_SECRET, TenantId.STANDALONE, at);

        assertEquals(BootstrapAdminAccount.Outcome.SKIPPED_ACCOUNTS_EXIST, outcome);
        assertEquals(1, users.saved.size(), "the existing account must not be touched");
        assertEquals(0, hasher.calls, "a skipped bootstrap must not even reach the expensive path");
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aShortSecretIsRefusedBeforeAnyHashing() {
        for (String tooShort : List.of("", "eleven-char")) {
            users.saved.clear();
            BootstrapAdminAccount.Outcome outcome =
                    bootstrap.run("admin", tooShort.toCharArray(), TenantId.STANDALONE, at);

            assertEquals(
                    BootstrapAdminAccount.Outcome.REJECTED_PASSWORD_TOO_SHORT, outcome, tooShort.length() + " chars");
        }
        users.saved.clear();
        assertEquals(
                BootstrapAdminAccount.Outcome.REJECTED_PASSWORD_TOO_SHORT,
                bootstrap.run("admin", null, TenantId.STANDALONE, at));
        assertTrue(users.saved.isEmpty());
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aLoginNameThatIsNotPlainAsciiWordCharactersIsRefused() {
        for (String bad : List.of("ab", "-admin", "admin user", "admin@corp", "ADMIN\u00dcl")) {
            assertEquals(
                    BootstrapAdminAccount.Outcome.REJECTED_INVALID_LOGIN_NAME,
                    bootstrap.run(bad, GOOD_SECRET, TenantId.STANDALONE, at),
                    bad);
        }
        assertEquals(
                BootstrapAdminAccount.Outcome.REJECTED_INVALID_LOGIN_NAME,
                bootstrap.run("a".repeat(65), GOOD_SECRET, TenantId.STANDALONE, at));
        assertTrue(users.saved.isEmpty());
    }

    @Test
    void aPunctuationStartIsRefusedButADotOrUnderscoreInsideIsNot() {
        assertEquals(
                BootstrapAdminAccount.Outcome.REJECTED_INVALID_LOGIN_NAME,
                bootstrap.run(".admin", GOOD_SECRET, TenantId.STANDALONE, at));

        assertEquals(
                BootstrapAdminAccount.Outcome.CREATED,
                bootstrap.run("ops_admin.1", GOOD_SECRET, TenantId.STANDALONE, at));
    }

    private record SavedAdmin(UserAccount account, TenantId tenant, Set<Role> roles) {}

    private static final class InMemoryUsers implements UserStore {
        final List<SavedAdmin> saved = new ArrayList<>();
        final Map<UUID, Map<TenantId, Set<Role>>> memberships = new HashMap<>();
        /**
         * Set when the test is about the write's answer rather than the read's: the unique index refuses the
         * name even though {@link #hasAnyUser()} said the fleet was empty. That gap is a second instance
         * bootstrapping the same database a moment earlier, and no double can race itself into it - so the
         * stub says what the engine would say.
         */
        boolean anotherInstanceAlreadyWon;

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            if (anotherInstanceAlreadyWon) {
                throw new LoginNameAlreadyTakenException(account.loginName());
            }
            saved.add(new SavedAdmin(account, homeTenant, roles));
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            for (int i = 0; i < saved.size(); i++) {
                SavedAdmin entry = saved.get(i);
                if (entry.account().id().equals(userId)) {
                    UserAccount rotated = new UserAccount(
                            entry.account().id(),
                            entry.account().loginName(),
                            entry.account().displayName(),
                            passwordHash,
                            entry.account().origin(),
                            entry.account().status(),
                            false,
                            entry.account().createdAt());
                    saved.set(i, new SavedAdmin(rotated, entry.tenant(), entry.roles()));
                }
            }
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            return saved.stream()
                    .map(SavedAdmin::account)
                    .filter(a -> a.loginName().equals(loginName))
                    .findFirst();
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return saved.stream()
                    .map(SavedAdmin::account)
                    .filter(a -> a.id().equals(id))
                    .findFirst();
        }

        @Override
        public List<UserStore.TenantMember> membersIn(TenantId tenant) {
            return saved.stream()
                    .filter(entry -> entry.tenant().equals(tenant))
                    .map(entry -> new UserStore.TenantMember(
                            entry.account().id(),
                            entry.account().loginName(),
                            entry.account().displayName(),
                            entry.roles(),
                            entry.account().status(),
                            entry.account().passwordChangeRequired(),
                            false))
                    .toList();
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            return saved.stream()
                    .filter(s -> s.account().id().equals(userId) && s.tenant().equals(tenant))
                    .findFirst()
                    .map(SavedAdmin::roles)
                    .orElse(Set.of());
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            memberships.computeIfAbsent(userId, k -> new HashMap<>()).merge(tenant, roles, (held, added) -> {
                Set<Role> union = new HashSet<>(held);
                union.addAll(added);
                return Set.copyOf(union);
            });
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            Set<Role> held = memberships.getOrDefault(userId, Map.of()).getOrDefault(tenant, Set.of());
            memberships
                    .getOrDefault(userId, Map.of())
                    .computeIfPresent(
                            tenant,
                            (key, current) -> current.stream()
                                    .filter(role -> !roles.contains(role))
                                    .collect(Collectors.toSet()));
            return (int) held.stream().filter(roles::contains).count();
        }

        @Override
        public List<Membership> membershipsOf(UUID userId) {
            return memberships.getOrDefault(userId, Map.of()).entrySet().stream()
                    .map(entry -> new Membership(entry.getKey(), entry.getValue()))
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
            return !saved.isEmpty();
        }
    }

    private static final class RecordingHasher implements PasswordHasher {
        int calls;

        @Override
        public String hash(char[] password) {
            calls++;
            return "$argon2id$v=19$m=19456,t=2,p=1$ZmFrZXNhbHRmYWtlc2FsdA$fake";
        }

        @Override
        public boolean matches(char[] password, String encoded) {
            return false;
        }

        @Override
        public void burn(char[] password) {
            calls++;
        }
    }
}
