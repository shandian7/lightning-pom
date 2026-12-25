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
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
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
 * The list that makes the revoke route reversible.
 *
 * <p>The load-bearing assertion is the ordinary one: an id this list prints has to be an id
 * {@code GrantMembershipUseCase} accepts. Everything else is the shape of the source — this tenant's chain,
 * removals only, and a walk that admits when it stopped.
 */
class ListFormerTenantMembersUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f1"));
    private static final TenantId ELSEWHERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);

    @Test
    void aRemovedPersonIsListedWithTheIdTheGrantRouteNeeds() {
        Users users = new Users();
        UUID admin = users.account("former.admin", HOME, Set.of(Role.OWNER));
        UUID gone = users.account("former.gone", HOME, Set.of());
        Chains chains = new Chains();
        chains.revoke(HOME, gone, NOW);

        ListFormerTenantMembersUseCase.FormerReading reading =
                new ListFormerTenantMembersUseCase(users, chains, 500, 50_000).list(owner(admin));

        assertEquals(1, reading.members().size(), "one person left, one row out: " + reading.members());
        ListFormerTenantMembersUseCase.FormerMember member = reading.members().getFirst();
        assertEquals(gone, member.userId(), "the id is the one /tenants/members takes");
        assertEquals("former.gone", member.loginName(), "with a name an operator can recognise");
        assertEquals(NOW, member.removedAt());
        assertTrue(reading.complete(), "a short chain is read to the end");
    }

    @Test
    void someoneWhoCameBackIsNoLongerAFormerMember() {
        Users users = new Users();
        UUID admin = users.account("back.admin", HOME, Set.of(Role.OWNER));
        UUID person = users.account("back.person", HOME, Set.of(Role.OBSERVER));
        Chains chains = new Chains();
        chains.revoke(HOME, person, NOW);

        ListFormerTenantMembersUseCase.FormerReading reading =
                new ListFormerTenantMembersUseCase(users, chains, 500, 50_000).list(owner(admin));

        assertTrue(
                reading.members().isEmpty(),
                "the roster already shows this person; a second list of them is two answers to one question");

        users.setRoles(person, HOME, Set.of());
        assertEquals(
                1,
                new ListFormerTenantMembersUseCase(users, chains, 500, 50_000)
                        .list(owner(admin))
                        .members()
                        .size(),
                "and the same read shows them again once they are actually out");
    }

    @Test
    void removedTwiceIsOnePersonAndTheLaterRemovalIsWhatShows() {
        Users users = new Users();
        UUID admin = users.account("twice.admin", HOME, Set.of(Role.OWNER));
        UUID person = users.account("twice.person", HOME, Set.of());
        Chains chains = new Chains();
        chains.revoke(HOME, person, NOW);
        chains.revoke(HOME, person, NOW.plusSeconds(600));

        ListFormerTenantMembersUseCase.FormerReading reading =
                new ListFormerTenantMembersUseCase(users, chains, 500, 50_000).list(owner(admin));

        assertEquals(
                1, reading.members().size(), "left, came back, left again is one person, not two rows to grant twice");
        assertEquals(
                NOW.plusSeconds(600),
                reading.members().getFirst().removedAt(),
                "and the removal on show is the one still in effect");
    }

    @Test
    void onlyThisTenantsChainIsRead() {
        Users users = new Users();
        UUID admin = users.account("quiet.admin", HOME, Set.of(Role.OWNER));
        UUID stranger = users.account("quiet.stranger", ELSEWHERE, Set.of());
        Chains chains = new Chains();
        chains.revoke(ELSEWHERE, stranger, NOW);

        ListFormerTenantMembersUseCase.FormerReading reading =
                new ListFormerTenantMembersUseCase(users, chains, 500, 50_000).list(owner(admin));

        assertTrue(
                reading.members().isEmpty(), "another tenant's removals are not this tenant's list of people it lost");
    }

    @Test
    void theWalkReportsStoppingRatherThanClaimingEverybody() {
        Users users = new Users();
        UUID admin = users.account("long.admin", HOME, Set.of(Role.OWNER));
        Chains chains = new Chains();
        List<UUID> removed = new ArrayList<>();
        for (int index = 0; index < 12; index++) {
            UUID person = users.account("long.person." + index, HOME, Set.of());
            removed.add(person);
            chains.revoke(HOME, person, NOW.plusSeconds(index));
        }

        ListFormerTenantMembersUseCase.FormerReading reading =
                new ListFormerTenantMembersUseCase(users, chains, 5, 10).list(owner(admin));

        assertFalse(
                reading.complete(),
                "the cap stopped the walk at 10 of 12 events, and a list that cannot say so reads as "
                        + "\"nobody else was ever removed here\"");
        assertEquals(10, reading.eventsRead());
        assertEquals(10, reading.members().size(), "what the trail showed within the cap is what comes back");
    }

    @Test
    void newestRemovalIsFirst() {
        Users users = new Users();
        UUID admin = users.account("order.admin", HOME, Set.of(Role.OWNER));
        UUID early = users.account("order.early", HOME, Set.of());
        UUID late = users.account("order.late", HOME, Set.of());
        Chains chains = new Chains();
        chains.revoke(HOME, early, NOW);
        chains.revoke(HOME, late, NOW.plusSeconds(60));

        List<UUID> listed = new ListFormerTenantMembersUseCase(users, chains, 500, 50_000)
                .list(owner(admin)).members().stream()
                        .map(ListFormerTenantMembersUseCase.FormerMember::userId)
                        .toList();

        assertEquals(
                List.of(late, early), listed, "an operator scanning for who we just lost reads the top of the list");
    }

    @Test
    void anOperatorMayNotReadWhoLeftTheTenant() {
        Users users = new Users();
        UUID operator = users.account("op.left", HOME, Set.of(Role.OPERATOR));

        assertThrows(
                AuthorizationException.class,
                () -> new ListFormerTenantMembersUseCase(users, new Chains(), 500, 50_000)
                        .list(new Principal(operator.toString(), HOME, Set.of(Role.OPERATOR))));
    }

    @Test
    void anAccountRowThatIsGoneStillYieldsTheId() {
        Users users = new Users();
        UUID admin = users.account("ghost.admin", HOME, Set.of(Role.OWNER));
        UUID ghost = UUID.randomUUID();
        Chains chains = new Chains();
        chains.revoke(HOME, ghost, NOW);

        ListFormerTenantMembersUseCase.FormerReading reading =
                new ListFormerTenantMembersUseCase(users, chains, 500, 50_000).list(owner(admin));

        assertEquals(
                1,
                reading.members().size(),
                "a removal this tenant performed does not disappear because the account row went away");
        assertEquals(ghost, reading.members().getFirst().userId());
        assertNull(reading.members().getFirst().loginName(), "the name is absent, the id is not");
    }

    @Test
    void anEventThatIsNotAMembershipRemovalIsNotSomebodyWhoLeft() {
        Users users = new Users();
        UUID admin = users.account("noise.admin", HOME, Set.of(Role.OWNER));
        UUID other = users.account("noise.other", HOME, Set.of());
        Chains chains = new Chains();
        chains.append(HOME, RevokeMembershipUseCase.ACTION, "user/not-a-uuid", NOW);
        chains.append(HOME, CreateUserUseCase.ACTION, "user/" + other, NOW.plusSeconds(1));
        chains.append(HOME, SetAccountStatusUseCase.DISABLE_ACTION, "user/" + other, NOW.plusSeconds(2));
        chains.revoke(HOME, other, NOW.plusSeconds(3));

        ListFormerTenantMembersUseCase.FormerReading reading =
                new ListFormerTenantMembersUseCase(users, chains, 500, 50_000).list(owner(admin));

        assertEquals(
                1,
                reading.members().size(),
                "a create and a suspension are not departures, and one unparseable target does not fail the "
                        + "read for the person who really left");
        assertEquals(other, reading.members().getFirst().userId());
    }

    @Test
    void theCallerWhoStandsNowhereSeesNothingOfTheOtherPlace() {
        Users users = new Users();
        UUID admin = users.account("switch.admin", HOME, Set.of(Role.OWNER));
        UUID person = users.account("switch.person", ELSEWHERE, Set.of());
        Chains chains = new Chains();
        chains.revoke(HOME, person, NOW);

        // The same account, switched into the tenant that never removed anybody.
        ListFormerTenantMembersUseCase.FormerReading reading = new ListFormerTenantMembersUseCase(
                        users, chains, 500, 50_000)
                .list(new Principal(admin.toString(), ELSEWHERE, Set.of(Role.OWNER)));

        assertTrue(
                reading.members().isEmpty(),
                "the tenant comes from the session, so the list follows where the operator is standing");
    }

    /**
     * The list asks the account store two questions - what each removed person is called now, and whether they
     * came back - once for the whole page. The fake's single-row reads throw, so a return to the per-person
     * loop reddens every test in this class; this one pins the batch shape the fix chose.
     */
    @Test
    void theAccountAndMembershipQuestionsAreAskedOnceForTheWholePage() {
        Users users = new Users();
        UUID admin = users.account("batch.admin", HOME, Set.of(Role.OWNER));
        UUID first = users.account("batch.first", HOME, Set.of());
        UUID second = users.account("batch.second", HOME, Set.of());
        Chains chains = new Chains();
        chains.revoke(HOME, first, NOW);
        chains.revoke(HOME, second, NOW.plusSeconds(10));

        ListFormerTenantMembersUseCase.FormerReading reading =
                new ListFormerTenantMembersUseCase(users, chains, 500, 50_000).list(owner(admin));

        assertEquals(2, reading.members().size());
        assertEquals(1, users.batchAccountReads, "one read for every former member's name");
        assertEquals(1, users.batchMembershipReads, "one read for every former member's membership check");
    }

    private static Principal owner(UUID person) {
        return new Principal(person.toString(), HOME, Set.of(Role.OWNER));
    }

    /**
     * A chain per tenant, read the way the port reads it: a page after a sequence number. Seq is assigned on
     * append, so paging is exercised rather than assumed.
     */
    private static final class Chains implements AuditRecorder {

        private final Map<TenantId, List<AuditChainEntry>> byTenant = new HashMap<>();

        void revoke(TenantId tenant, UUID person, Instant at) {
            append(tenant, RevokeMembershipUseCase.ACTION, AuditTargets.USER + person, at);
        }

        void append(TenantId tenant, String action, String target, Instant at) {
            List<AuditChainEntry> chain = byTenant.computeIfAbsent(tenant, key -> new ArrayList<>());
            long seq = chain.size() + 1L;
            chain.add(new AuditChainEntry(
                    seq,
                    AuditEvent.of(tenant, "actor", action, target, "detail", at),
                    "hash-" + seq,
                    "hash-" + (seq - 1)));
        }

        @Override
        public void append(AuditEvent event) {
            append(event.tenant(), event.action(), event.target(), event.occurredAt());
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            List<AuditChainEntry> chain = byTenant.getOrDefault(tenant, List.of());
            List<AuditChainEntry> after =
                    chain.stream().filter(entry -> entry.seq() > seq).toList();
            return after.size() <= limit ? after : after.subList(0, limit);
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            List<AuditChainEntry> chain = byTenant.getOrDefault(tenant, List.of());
            List<AuditChainEntry> before = chain.stream()
                    .filter(entry -> entry.seq() < seq)
                    .sorted((a, b) -> Long.compare(b.seq(), a.seq()))
                    .toList();
            return before.size() <= limit ? before : before.subList(0, limit);
        }
    }

    private static final class Users implements UserStore {

        private final List<UserAccount> accounts = new ArrayList<>();
        private final Map<UUID, Map<TenantId, Set<Role>>> grants = new HashMap<>();
        private int batchAccountReads;
        private int batchMembershipReads;

        UUID account(String login, TenantId tenant, Set<Role> roles) {
            UUID id = UUID.randomUUID();
            accounts.add(new UserAccount(
                    id,
                    login,
                    login,
                    "argon2-mock:x",
                    UserAccount.Origin.LOCAL,
                    UserAccount.Status.ACTIVE,
                    false,
                    NOW));
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(tenant, roles);
            return id;
        }

        void setRoles(UUID id, TenantId tenant, Set<Role> roles) {
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(tenant, roles);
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
            throw new UnsupportedOperationException("the list reads accounts for the whole page, not per row");
        }

        @Override
        public Map<UUID, UserAccount> findByIds(List<UUID> ids) {
            batchAccountReads++;
            Map<UUID, UserAccount> found = new HashMap<>();
            for (UUID id : ids) {
                accounts.stream()
                        .filter(account -> account.id().equals(id))
                        .findFirst()
                        .ifPresent(account -> found.put(id, account));
            }
            return Map.copyOf(found);
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            throw new UnsupportedOperationException("the list reads membership for the whole page, not per row");
        }

        @Override
        public Set<UUID> membersAmong(TenantId tenant, List<UUID> userIds) {
            batchMembershipReads++;
            Set<UUID> members = new HashSet<>();
            for (UUID userId : userIds) {
                if (!grants.getOrDefault(userId, Map.of())
                        .getOrDefault(tenant, Set.of())
                        .isEmpty()) {
                    members.add(userId);
                }
            }
            return Set.copyOf(members);
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            setRoles(userId, tenant, roles);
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
        public List<UserStore.TenantMember> membersIn(TenantId tenant) {
            throw new UnsupportedOperationException("not what this class is about");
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
