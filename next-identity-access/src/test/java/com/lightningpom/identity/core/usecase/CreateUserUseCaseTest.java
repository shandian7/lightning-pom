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
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleEscalationException;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.identity.core.identity.AccountPolicy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The door through which a second person arrives.
 *
 * <p>What is asserted here is what that door must never do: hand a caller an account that cannot sign in, let
 * anyone but an OWNER mint credentials, repeat the secret into the chain, or leave a password in a char array
 * somebody else still holds a reference to.
 */
class CreateUserUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000a1"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final String SECRET = "long-enough-secret";

    /** A login name whose shape is a canonical account id would live in both id spaces on the chain. */
    @Test
    void aLoginNameShapedLikeACanonicalAccountIdIsRefusedAtTheDoor() {
        Users users = new Users();
        CreateUserUseCase create = new CreateUserUseCase(
                users, new MarkingHasher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> create.create(
                        owner(),
                        "550e8400-e29b-41d4-a716-446655440000",
                        null,
                        SECRET.toCharArray(),
                        Set.of(Role.OPERATOR),
                        NOW),
                "a name in both id spaces is exactly the collision the rule exists for");
        assertTrue(
                refused.getMessage().contains("cannot look like an account id"),
                "the refusal must name the rule: " + refused.getMessage());
    }

    @Test
    void anOwnerCreatesAPersonWhoCanAlreadySignIn() {
        Users users = new Users();
        RecordingAudit audit = new RecordingAudit();
        CreateUserUseCase create =
                new CreateUserUseCase(users, new MarkingHasher(), audit, NoTransactionUnitOfWork.INSTANCE);

        UserAccount created =
                create.create(owner(), "ops.second", null, SECRET.toCharArray(), Set.of(Role.OPERATOR), NOW);

        assertEquals(
                Set.of(Role.OPERATOR),
                users.rolesOf(created.id(), HOME),
                "the home membership is part of creating the account, not a second call that may be forgotten");
        assertEquals(
                "ops.second",
                created.displayName(),
                "no display name given means the login name, so the person is never shown as blank");
        assertEquals(List.of(CreateUserUseCase.ACTION), audit.actions(), "one event for one creation");
        assertEquals("user/ops.second", audit.events.getFirst().target());
        assertEquals("role=OPERATOR", audit.events.getFirst().detail());
    }

    @Test
    void onlyAnOwnerMayMintCredentials() {
        CreateUserUseCase create = new CreateUserUseCase(
                new Users(), new MarkingHasher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        for (Role role : List.of(Role.OPERATOR, Role.OBSERVER)) {
            Principal caller = new Principal(UUID.randomUUID().toString(), HOME, Set.of(role));
            assertThrows(
                    AuthorizationException.class,
                    () -> create.create(caller, "whoever", null, SECRET.toCharArray(), Set.of(Role.OBSERVER), NOW),
                    role + " must not be able to create accounts");
        }
    }

    @Test
    void aLimitedProvisionerCannotCreateAnOwner() {
        Users users = new Users();
        CreateUserUseCase create = new CreateUserUseCase(
                users, new MarkingHasher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        PermissionContext.set(provisionerSnapshot());

        assertThrows(
                RoleEscalationException.class,
                () -> create.create(owner(), "too.privileged", null, SECRET.toCharArray(), Set.of(Role.OWNER), NOW));
        assertTrue(users.accounts.isEmpty());
    }

    @AfterEach
    void clearPermissions() {
        PermissionContext.clear();
    }

    @Test
    void anAccountWithNoRoleWouldNotBeCreatedAtAll() {
        CreateUserUseCase create = new CreateUserUseCase(
                new Users(), new MarkingHasher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> create.create(owner(), "nobody.here", null, SECRET.toCharArray(), Set.of(), NOW));
        assertTrue(
                refused.getMessage().contains("could not sign in"),
                "the message has to say why an empty role set is not a valid answer: " + refused.getMessage());
    }

    @Test
    void theSameRulesGuardBothDoors() {
        CreateUserUseCase create = new CreateUserUseCase(
                new Users(), new MarkingHasher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        char[] weak = "shorter!".toCharArray();

        IllegalArgumentException passwordRefused = assertThrows(
                IllegalArgumentException.class,
                () -> create.create(owner(), "valid.name", null, weak, Set.of(Role.OWNER), NOW));
        assertTrue(
                passwordRefused.getMessage().contains(String.valueOf(AccountPolicy.MIN_PASSWORD_LENGTH)),
                "the refusal names the bar it enforced: " + passwordRefused.getMessage());

        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(owner(), "-leading-separator", null, SECRET.toCharArray(), Set.of(Role.OWNER), NOW),
                "the bootstrap door refuses this name (BootstrapAdminAccountTest); this one has to as well, "
                        + "or the two rules drift and the stricter one becomes a surprise");
    }

    @Test
    void aRefusalQuotesWhatItWasGivenWithoutQuotingKilobytes() {
        CreateUserUseCase create = new CreateUserUseCase(
                new Users(), new MarkingHasher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        String input = "x".repeat(500) + "!";

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> create.create(owner(), input, null, SECRET.toCharArray(), Set.of(Role.OWNER), NOW));
        assertTrue(
                refused.getMessage().length() < 300,
                "the message echoes at most a bounded prefix: "
                        + refused.getMessage().length());
    }

    /**
     * The column is VARCHAR(128) in both dialects. Measured on a real MySQL 26.10 (2026-11-05): a 200-character
     * name is refused by the engine and the account row and its chain event both roll back, so the operator's
     * 500 is the same shape as the ledger truncation — while SQLite stores all 200 and the account appears.
     * The door therefore has to answer before the write.
     */
    @Test
    void aDisplayNameLongerThanTheColumnIsRefusedBeforeAnythingIsWritten() {
        Users users = new Users();
        RecordingAudit audit = new RecordingAudit();
        CreateUserUseCase create =
                new CreateUserUseCase(users, new MarkingHasher(), audit, NoTransactionUnitOfWork.INSTANCE);
        String longName = "n".repeat(AccountPolicy.MAX_DISPLAY_NAME_CHARS + 1);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> create.create(owner(), "long.name", longName, SECRET.toCharArray(), Set.of(Role.OWNER), NOW));
        assertTrue(
                refused.getMessage().contains(String.valueOf(AccountPolicy.MAX_DISPLAY_NAME_CHARS)),
                "the refusal names the bar it enforced: " + refused.getMessage());
        assertTrue(
                refused.getMessage().contains("got " + longName.length()),
                "and says how far over it the caller was: " + refused.getMessage());
        assertTrue(users.accounts.isEmpty(), "a creation that was refused wrote no account");
        assertTrue(audit.events.isEmpty(), "and left no chain event, so it burned no sequence number");
    }

    @Test
    void aDisplayNameExactlyAtTheColumnIsKeptAndATrimmedOneIsMeasuredAfterTrimming() {
        Users users = new Users();
        CreateUserUseCase create = new CreateUserUseCase(
                users, new MarkingHasher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        String exact = "n".repeat(AccountPolicy.MAX_DISPLAY_NAME_CHARS);

        assertEquals(
                exact,
                create.create(owner(), "edge.exact", exact, SECRET.toCharArray(), Set.of(Role.OWNER), NOW)
                        .displayName(),
                "the boundary is the width, not one less than it");
        assertEquals(
                exact,
                create.create(
                                owner(),
                                "edge.spaced",
                                "  " + exact + "  ",
                                SECRET.toCharArray(),
                                Set.of(Role.OWNER),
                                NOW)
                        .displayName(),
                "what is stored is the trimmed name, so what is measured against the column is the trimmed name");
    }

    @Test
    void aTakenLoginNameLeavesNoEventBehind() {
        Users users = new Users();
        users.taken = "already.here";
        RecordingAudit audit = new RecordingAudit();
        CreateUserUseCase create =
                new CreateUserUseCase(users, new MarkingHasher(), audit, NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                LoginNameAlreadyTakenException.class,
                () -> create.create(owner(), "already.here", null, SECRET.toCharArray(), Set.of(Role.OWNER), NOW));
        assertTrue(
                audit.events.isEmpty(),
                "a creation that did not happen does not get a chain record, and does not burn a sequence number");
    }

    @Test
    void theSecretStaysOutOfTheChainAndOutOfTheArrayWeWereHanded() {
        Users users = new Users();
        RecordingAudit audit = new RecordingAudit();
        CreateUserUseCase create =
                new CreateUserUseCase(users, new MarkingHasher(), audit, NoTransactionUnitOfWork.INSTANCE);
        char[] password = SECRET.toCharArray();

        UserAccount created = create.create(owner(), "secret.check", "Secret Check", password, Set.of(Role.OWNER), NOW);

        assertTrue(
                new String(password).chars().allMatch(character -> character == 0),
                "the caller's copy is cleared once it has been hashed");
        assertEquals(
                "argon2-mock:" + SECRET,
                users.storedHash,
                "the store receives the hasher's output for exactly the password it was given");
        String chain = audit.events.stream()
                .map(event -> event.action() + event.target() + event.detail())
                .reduce("", String::concat);
        assertFalse(chain.contains(SECRET), "the audit trail carries neither the password: " + chain);
        assertFalse(chain.contains(users.storedHash), "nor the stored hash, which is a secret too: " + chain);
        assertEquals(users.storedHash, created.passwordHash());
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), HOME, Set.of(Role.OWNER));
    }

    private static PermissionSnapshot provisionerSnapshot() {
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(Set.of(Action.PROVISION_USER), Set.of(), Set.of(), scopes, false, List.of());
    }

    private static final class Users implements UserStore {

        private final Map<UUID, Map<TenantId, Set<Role>>> grants = new HashMap<>();
        private final List<UserAccount> accounts = new ArrayList<>();
        private String storedHash = "";
        private String taken = "";

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            if (account.loginName().equals(taken)) {
                throw new LoginNameAlreadyTakenException(account.loginName());
            }
            accounts.add(account);
            storedHash = account.passwordHash();
            grants.computeIfAbsent(account.id(), key -> new HashMap<>()).put(homeTenant, Set.copyOf(roles));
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
        public List<UserStore.TenantMember> membersIn(TenantId tenant) {
            return accounts.stream()
                    .filter(account ->
                            grants.getOrDefault(account.id(), Map.of()).containsKey(tenant))
                    .sorted((left, right) -> left.loginName().compareTo(right.loginName()))
                    .map(account -> new UserStore.TenantMember(
                            account.id(),
                            account.loginName(),
                            account.displayName(),
                            grants.get(account.id()).get(tenant),
                            account.status(),
                            account.passwordChangeRequired(),
                            false))
                    .toList();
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
            Set<Role> held = grants.getOrDefault(userId, new HashMap<>()).getOrDefault(tenant, Set.of());
            grants.getOrDefault(userId, new HashMap<>())
                    .computeIfPresent(
                            tenant,
                            (key, current) -> current.stream()
                                    .filter(role -> !roles.contains(role))
                                    .collect(Collectors.toSet()));
            return (int) held.stream().filter(roles::contains).count();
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
     * Deterministic and reversible: it embeds the password it was given so a test can prove the secret did not
     * reach the chain — a real Argon2 hash would make that check impossible to read.
     */
    private static final class MarkingHasher implements PasswordHasher {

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
