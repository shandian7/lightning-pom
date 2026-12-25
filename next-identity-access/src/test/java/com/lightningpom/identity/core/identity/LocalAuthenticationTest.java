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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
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
 * Rejection is the part of authentication an attacker reads, so the assertions here are about cost as
 * much as about outcome: every path that gives back "no" also pays one derivation, which is what stops
 * response timing from becoming an account-enumeration oracle.
 */
class LocalAuthenticationTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-02T08:00:00Z");

    private final Users users = new Users();
    private final FakeHasher hasher = new FakeHasher();
    private final LocalAuthentication auth = new LocalAuthentication(users, hasher);

    @Test
    void anActiveLocalUserWithARoleInTheTenantBecomesAPrincipal() {
        UUID id = users.add(UserAccount.local(UUID.randomUUID(), "alice", "Alice", verifier("s3cret-long-enough"), AT));
        users.grant(id, TENANT, Set.of(Role.OWNER, Role.OPERATOR));

        Principal principal = auth.authenticate("alice", "s3cret-long-enough".toCharArray(), TENANT)
                .orElseThrow();

        assertEquals(id.toString(), principal.id());
        assertEquals(TENANT, principal.tenant());
        assertEquals(Set.of(Role.OWNER, Role.OPERATOR), principal.roles());
        assertEquals(0, hasher.burns, "a real verifier was available, so nothing needed padding");
        assertEquals(1, hasher.matches);
    }

    @Test
    void aSuspendedTenantRejectsAnOtherwiseValidLogin() {
        UUID alice =
                users.add(UserAccount.local(UUID.randomUUID(), "alice", "Alice", verifier("s3cret-long-enough"), AT));
        users.grant(alice, TENANT, Set.of(Role.OWNER));
        LocalAuthentication suspended = new LocalAuthentication(users, hasher, new TenantStore() {
            @Override
            public void create(TenantId tenant, String displayName, Instant at) {}

            @Override
            public Optional<String> displayNameOf(TenantId tenant) {
                return Optional.empty();
            }

            @Override
            public TenantStatus statusOf(TenantId tenant) {
                return TenantStatus.SUSPENDED;
            }
        });

        assertTrue(suspended
                .authenticate("alice", "s3cret-long-enough".toCharArray(), TENANT)
                .isEmpty());
        assertEquals(1, hasher.burns);
    }

    @Test
    void everyRejectionCostsTheSameOneDerivation() {
        UUID alice =
                users.add(UserAccount.local(UUID.randomUUID(), "alice", "Alice", verifier("s3cret-long-enough"), AT));
        users.grant(alice, TENANT, Set.of(Role.OWNER));
        UUID disabled = users.add(new UserAccount(
                UUID.randomUUID(),
                "carol",
                "Carol",
                verifier("s3cret-long-enough"),
                UserAccount.Origin.LOCAL,
                UserAccount.Status.DISABLED,
                false,
                AT));
        users.grant(disabled, TENANT, Set.of(Role.OWNER));
        UUID federated = users.add(new UserAccount(
                UUID.randomUUID(),
                "dave",
                "Dave",
                null,
                UserAccount.Origin.OIDC,
                UserAccount.Status.ACTIVE,
                false,
                AT));
        users.grant(federated, TENANT, Set.of(Role.OBSERVER));

        hasher.reset();
        assertTrue(auth.authenticate("nobody", "s3cret-long-enough".toCharArray(), TENANT)
                .isEmpty());
        assertEquals(1, hasher.burns, "unknown login");

        hasher.reset();
        assertTrue(auth.authenticate("carol", "s3cret-long-enough".toCharArray(), TENANT)
                .isEmpty());
        assertEquals(1, hasher.burns, "disabled account");

        hasher.reset();
        assertTrue(auth.authenticate("dave", "s3cret-long-enough".toCharArray(), TENANT)
                .isEmpty());
        assertEquals(1, hasher.burns, "accounts that only sign in elsewhere");

        hasher.reset();
        assertTrue(auth.authenticate("alice", null, TENANT).isEmpty());
        assertEquals(1, hasher.burns, "a null password is refused without skipping the cost");
    }

    @Test
    void aWrongPasswordFailsThroughMatchesNotThroughBurn() {
        UUID id = users.add(UserAccount.local(UUID.randomUUID(), "erin", "Erin", verifier("right-one"), AT));
        users.grant(id, TENANT, Set.of(Role.OPERATOR));

        assertTrue(auth.authenticate("erin", "wrong-one".toCharArray(), TENANT).isEmpty());

        assertEquals(1, hasher.matches);
        assertEquals(0, hasher.burns, "the derivation already happened inside matches()");
    }

    @Test
    void aCorrectPasswordWithoutARoleInThisTenantIsNotAPrincipal() {
        UUID id = users.add(UserAccount.local(UUID.randomUUID(), "frank", "Frank", verifier("right-one"), AT));
        users.grant(id, new TenantId(UUID.randomUUID()), Set.of(Role.OWNER));

        assertTrue(auth.authenticate("frank", "right-one".toCharArray(), TENANT).isEmpty());
        assertEquals(1, hasher.matches, "the credential was valid; only the tenant said no");
    }

    private static String verifier(String password) {
        return "HASH:" + password;
    }

    private static final class FakeHasher implements PasswordHasher {
        int burns;
        int matches;

        void reset() {
            burns = 0;
            matches = 0;
        }

        @Override
        public String hash(char[] password) {
            return verifier(new String(password));
        }

        @Override
        public boolean matches(char[] password, String encoded) {
            matches++;
            return password != null && encoded != null && encoded.equals(verifier(new String(password)));
        }

        @Override
        public void burn(char[] password) {
            burns++;
        }
    }

    private static final class Users implements UserStore {
        final Map<String, UserAccount> byLogin = new HashMap<>();
        final Map<UUID, Map<TenantId, Set<Role>>> grants = new HashMap<>();

        UUID add(UserAccount account) {
            byLogin.put(account.loginName(), account);
            return account.id();
        }

        void grant(UUID userId, TenantId tenant, Set<Role> roles) {
            grants.computeIfAbsent(userId, k -> new HashMap<>()).put(tenant, roles);
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            add(account);
            grant(account.id(), homeTenant, roles);
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            byLogin.values().removeIf(account -> {
                if (!account.id().equals(userId)) {
                    return false;
                }
                byLogin.put(
                        account.loginName(),
                        new UserAccount(
                                account.id(),
                                account.loginName(),
                                account.displayName(),
                                passwordHash,
                                account.origin(),
                                account.status(),
                                false,
                                account.createdAt()));
                return true;
            });
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            return Optional.ofNullable(byLogin.get(loginName));
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return byLogin.values().stream().filter(a -> a.id().equals(id)).findFirst();
        }

        @Override
        public List<UserStore.TenantMember> membersIn(TenantId tenant) {
            return grants.entrySet().stream()
                    .filter(entry -> entry.getValue().containsKey(tenant))
                    .sorted(Map.Entry.comparingByKey())
                    .map(entry -> {
                        UserAccount account = byLogin.values().stream()
                                .filter(candidate -> candidate.id().equals(entry.getKey()))
                                .findFirst()
                                .orElse(null);
                        return new UserStore.TenantMember(
                                entry.getKey(),
                                account == null ? "u-" + entry.getKey() : account.loginName(),
                                account == null ? "member" : account.displayName(),
                                entry.getValue().get(tenant),
                                account == null ? UserAccount.Status.ACTIVE : account.status(),
                                account != null && account.passwordChangeRequired(),
                                false);
                    })
                    .toList();
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            return grants.getOrDefault(userId, Map.of()).getOrDefault(tenant, Set.of());
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            grants.computeIfAbsent(userId, k -> new HashMap<>()).merge(tenant, roles, (held, added) -> {
                Set<Role> union = new HashSet<>(held);
                union.addAll(added);
                return Set.copyOf(union);
            });
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            Set<Role> held = rolesOf(userId, tenant);
            grants.getOrDefault(userId, Map.of())
                    .replace(
                            tenant,
                            held.stream().filter(role -> !roles.contains(role)).collect(Collectors.toSet()));
            return (int) held.stream().filter(roles::contains).count();
        }

        @Override
        public List<Membership> membershipsOf(UUID userId) {
            return grants.getOrDefault(userId, Map.of()).entrySet().stream()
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
            return !byLogin.isEmpty();
        }
    }
}
