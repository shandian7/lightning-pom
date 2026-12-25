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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.AuthorizationException;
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
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Who is in this tenant — the question the two membership write endpoints already assume and nothing else
 * answered.
 *
 * <p>What is pinned here is the binding, not the formatting: the answer is bounded by the tenant the caller is
 * standing in, so a caller cannot ask about another one even by passing an id, and the roles that come back are
 * the roles held *there*.
 */
class ListTenantMembersUseCaseTest {

    private static final TenantId HERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000b1"));
    private static final TenantId THERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);

    @Test
    void anOwnerSeesThePeopleInTheTenantTheyAreStandingIn() {
        Users users = new Users();
        UUID alice = users.account("alice");
        UUID bob = users.account("bob");
        users.grant(alice, HERE, Set.of(Role.OWNER));
        users.grant(bob, HERE, Set.of(Role.OPERATOR, Role.OBSERVER));
        users.grant(bob, THERE, Set.of(Role.OWNER));

        List<UserStore.TenantMember> members = new ListTenantMembersUseCase(users)
                .page(new Principal(alice.toString(), HERE, Set.of(Role.OWNER)), PageRequest.of(1, 20))
                .records();

        assertEquals(
                List.of("alice", "bob"),
                members.stream().map(UserStore.TenantMember::loginName).toList(),
                "ordered by login name so two reloads look the same");
        assertEquals(Set.of(Role.OWNER), rolesOf(members, alice), "the caller is in their own list");
        assertEquals(
                Set.of(Role.OPERATOR, Role.OBSERVER),
                rolesOf(members, bob),
                "with the roles held in THIS tenant, not the ones held elsewhere");
        assertEquals(2, members.size(), "the other tenant's members are not visible from here");
    }

    @Test
    void theRolesOfAnotherTenantDoNotLeakThroughACommonMember() {
        Users users = new Users();
        UUID carol = users.account("carol");
        users.grant(carol, HERE, Set.of(Role.OBSERVER));
        users.grant(carol, THERE, Set.of(Role.OWNER));

        List<UserStore.TenantMember> here = new ListTenantMembersUseCase(users)
                .page(new Principal(carol.toString(), HERE, Set.of(Role.OWNER)), PageRequest.of(1, 20))
                .records();

        assertEquals(
                Set.of(Role.OBSERVER),
                rolesOf(here, carol),
                "one person, two tenants: the projection answers for one tenant only");
    }

    @Test
    void readingTheListIsNotPartOfManagingIt() {
        Users users = new Users();
        ListTenantMembersUseCase list = new ListTenantMembersUseCase(users);

        for (Role role : List.of(Role.OPERATOR, Role.OBSERVER)) {
            Principal caller = new Principal(UUID.randomUUID().toString(), HERE, Set.of(role));
            assertThrows(
                    AuthorizationException.class,
                    () -> list.page(caller, PageRequest.of(1, 20)),
                    role + " must not read who else is in the tenant until somebody decides otherwise");
        }
    }

    @Test
    void anEmptyTenantIsAnEmptyListNotAMissingResource() {
        List<UserStore.TenantMember> members = new ListTenantMembersUseCase(new Users())
                .page(new Principal(UUID.randomUUID().toString(), HERE, Set.of(Role.OWNER)), PageRequest.of(1, 20))
                .records();

        assertTrue(members.isEmpty(), "\"nobody here yet\" is a fact about the tenant, not a 404");
    }

    @Test
    void aMemberStillOnSomeoneElsersPasswordShowsUpAsSuch() {
        Users users = new Users();
        UUID settled = users.account("settled.person", UserAccount.Status.ACTIVE, false);
        UUID owed = users.account("owed.person", UserAccount.Status.ACTIVE, true);
        users.grant(settled, HERE, Set.of(Role.OPERATOR));
        users.grant(owed, HERE, Set.of(Role.OPERATOR));

        List<UserStore.TenantMember> members = new ListTenantMembersUseCase(users)
                .page(new Principal(settled.toString(), HERE, Set.of(Role.OWNER)), PageRequest.of(1, 20))
                .records();

        assertEquals(2, members.size(), "both are members of this tenant");
        assertTrue(
                flagOf(members, owed),
                "the member still using the password somebody chose for them is the one the flag names");
        assertFalse(flagOf(members, settled), "and the flag is per account, not a blanket on the tenant's roster");
    }

    @Test
    void aDisabledAccountStillShowsSoTheOperatorCanSeeWhatTheyHave() {
        Users users = new Users();
        UUID dormant = users.account("dormant", UserAccount.Status.DISABLED);
        users.grant(dormant, HERE, Set.of(Role.OPERATOR));

        List<UserStore.TenantMember> members = new ListTenantMembersUseCase(users)
                .page(new Principal(dormant.toString(), HERE, Set.of(Role.OWNER)), PageRequest.of(1, 20))
                .records();

        assertEquals(
                UserAccount.Status.DISABLED,
                members.getFirst().status(),
                "a member who cannot sign in is still a member, and the list is where that becomes visible");
        assertFalse(
                members.toString().contains("$argon2id"),
                "the projection has no place to put a password hash: " + members);
    }

    private static boolean flagOf(List<UserStore.TenantMember> members, UUID id) {
        return members.stream()
                .filter(member -> member.userId().equals(id))
                .findFirst()
                .orElseThrow()
                .passwordChangeRequired();
    }

    private static Set<Role> rolesOf(List<UserStore.TenantMember> members, UUID id) {
        return members.stream()
                .filter(member -> member.userId().equals(id))
                .findFirst()
                .orElseThrow()
                .roles();
    }

    private static final class Users implements UserStore {

        private final Map<UUID, Map<TenantId, Set<Role>>> grants = new HashMap<>();
        private final List<UserAccount> accounts = new ArrayList<>();

        UUID account(String login) {
            return account(login, UserAccount.Status.ACTIVE);
        }

        UUID account(String login, UserAccount.Status status) {
            return account(login, status, false);
        }

        UUID account(String login, UserAccount.Status status, boolean passwordChangeRequired) {
            UUID id = UUID.randomUUID();
            accounts.add(new UserAccount(
                    id,
                    login,
                    login,
                    "$argon2id$v=19$m=1,t=1,p=1$AA$BB",
                    UserAccount.Origin.LOCAL,
                    status,
                    passwordChangeRequired,
                    NOW));
            return id;
        }

        void grant(UUID id, TenantId tenant, Set<Role> roles) {
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(tenant, roles);
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            accounts.add(account);
            grant(account.id(), homeTenant, roles);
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
            grant(userId, tenant, roles);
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
}
