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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditActions;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * How a verified external identity becomes a caller.
 *
 * <p>The load-bearing assertions are the two directions of the binding: a subject already bound is answered by the
 * binding alone even when the issuer's username changed, and an account bound to one subject is never moved to
 * another by a claim that happens to match. Everything else is the first sign-in's matching policy and the
 * refusals that must not leak which one they were.
 */
class ResolveOidcLoginUseCaseTest {

    private static final TenantId HOME = TenantId.STANDALONE;
    private static final TenantId OTHER = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e8"));
    private static final String ISSUER = "https://id.example.test";
    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void aPreferredUsernameAloneNeverMatchesAnAccount() {
        Users users = new Users();
        users.add("alice", "Alice", Role.OBSERVER, HOME);
        Identities identities = new Identities();

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> resolve(users, identities, new RecordingAudit())
                        .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", null, false), NOW));

        assertEquals(OidcLoginRejectedException.Reason.NO_LOCAL_ACCOUNT, refused.reason());
        assertTrue(
                identities.findUserId(ISSUER, "subject-alice").isEmpty(),
                "a mutable claim someone can type must not claim an account");
    }

    @Test
    void aVerifiedEmailBindsANonPrivilegedAccount() {
        Users users = new Users();
        UUID alice = users.add("alice@example.test", "Alice", Role.OBSERVER, HOME);
        Identities identities = new Identities();
        RecordingAudit audit = new RecordingAudit();

        ResolveOidcLoginUseCase.Result result = resolve(users, identities, audit)
                .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", "alice@example.test", true), NOW);

        assertEquals(alice.toString(), result.principal().id(), "the local account is the person");
        assertEquals(HOME, result.principal().tenant());
        assertEquals(Set.of(Role.OBSERVER), result.principal().roles());
        assertTrue(result.newlyBound(), "the first sign-in is the one that writes the binding");
        assertEquals(alice, identities.findUserId(ISSUER, "subject-alice").orElseThrow());
        assertEquals(1, audit.events.size(), "one binding, one chain row");
        assertEquals(AuditActions.OIDC_BIND, audit.events.getFirst().action());
        assertEquals(AuditTargets.USER + alice, audit.events.getFirst().target());
        assertTrue(
                audit.events.getFirst().detail().contains("issuer=" + ISSUER),
                audit.events.getFirst().detail());
        assertTrue(
                audit.events.getFirst().detail().contains("subject=subject-alice"),
                audit.events.getFirst().detail());
    }

    /**
     * A verified address proves the issuer controls the mailbox, not that the person holding it is the local owner.
     * A recycled address would otherwise hand out OWNER, so the automatic door is closed for every privileged role
     * and the explicit {@code /me/oidc-bind} route is the only one left.
     */
    @Test
    void aPrivilegedAccountIsNotBoundFromAVerifiedEmail() {
        for (Role role : List.of(Role.OWNER, Role.OPERATOR)) {
            Users users = new Users();
            users.add("alice@example.test", "Alice", role, HOME);
            Identities identities = new Identities();

            OidcLoginRejectedException refused = assertThrows(
                    OidcLoginRejectedException.class,
                    () -> resolve(users, identities, new RecordingAudit())
                            .resolve(
                                    new OidcIdentity(ISSUER, "subject-alice", "alice", "alice@example.test", true),
                                    NOW),
                    role + " may not be claimed by an address");

            assertEquals(
                    OidcLoginRejectedException.Reason.NO_LOCAL_ACCOUNT,
                    refused.reason(),
                    "the refusal is the same shape as 'no such account', so it does not disclose the account");
            assertTrue(identities.findUserId(ISSUER, "subject-alice").isEmpty(), "the refusal binds nothing");
        }
    }

    @Test
    void aPrivilegedAccountHeldInAnotherTenantIsAlsoRefused() {
        Users users = new Users();
        UUID alice = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
        UserAccount account = UserAccount.local(alice, "alice@example.test", "Alice", "hash", NOW);
        users.byId.put(alice, account);
        users.byLogin.put("alice@example.test", account);
        users.memberships.put(
                alice,
                List.of(
                        new UserStore.Membership(HOME, Set.of(Role.OBSERVER)),
                        new UserStore.Membership(OTHER, Set.of(Role.OWNER))));

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> resolve(users, new Identities(), new RecordingAudit())
                        .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", "alice@example.test", true), NOW));

        assertEquals(
                OidcLoginRejectedException.Reason.NO_LOCAL_ACCOUNT,
                refused.reason(),
                "privilege anywhere is enough: the same person can switch into that tenant");
    }

    @Test
    void aVerifiedEmailMatchesWhenThePreferredUsernameDoesNot() {
        Users users = new Users();
        UUID alice = users.add("alice@example.test", "Alice", Role.OBSERVER, HOME);
        Identities identities = new Identities();

        ResolveOidcLoginUseCase.Result result = resolve(users, identities, new RecordingAudit())
                .resolve(
                        new OidcIdentity(ISSUER, "subject-alice", "not-a-local-name", "alice@example.test", true), NOW);

        assertEquals(alice.toString(), result.principal().id());
        assertTrue(result.newlyBound());
    }

    @Test
    void anUnverifiedEmailIsNotEvidenceOfTheMailbox() {
        Users users = new Users();
        users.add("alice@example.test", "Alice", Role.OBSERVER, HOME);
        Identities identities = new Identities();

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> resolve(users, identities, new RecordingAudit())
                        .resolve(
                                new OidcIdentity(
                                        ISSUER, "subject-alice", "not-a-local-name", "alice@example.test", false),
                                NOW));

        assertEquals(OidcLoginRejectedException.Reason.NO_LOCAL_ACCOUNT, refused.reason());
        assertTrue(identities.findUserId(ISSUER, "subject-alice").isEmpty(), "a refusal binds nothing");
    }

    @Test
    void aSecondSignInIsAnsweredByTheSubjectEvenWhenTheUsernameChanged() {
        Users users = new Users();
        UUID alice = users.add("alice", "Alice", Role.OWNER, HOME);
        users.add("bob", "Bob", Role.OWNER, HOME);
        Identities identities = new Identities();
        identities.prebind(alice, ISSUER, "subject-alice");

        ResolveOidcLoginUseCase.Result second = resolve(users, identities, new RecordingAudit())
                .resolve(new OidcIdentity(ISSUER, "subject-alice", "bob", null, false), NOW);

        assertEquals(alice.toString(), second.principal().id(), "the binding wins over a renamed claim");
        assertFalse(second.newlyBound(), "a second sign-in is not a second binding");
    }

    @Test
    void aDisabledAccountIsRefused() {
        Users users = new Users();
        UUID alice = users.add("alice", "Alice", Role.OWNER, HOME);
        users.disable(alice);
        Identities identities = new Identities();
        identities.prebind(alice, ISSUER, "subject-alice");

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> resolve(users, identities, new RecordingAudit())
                        .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", null, false), NOW));

        assertEquals(OidcLoginRejectedException.Reason.DISABLED, refused.reason());
        assertEquals(
                alice,
                identities.findUserId(ISSUER, "subject-alice").orElseThrow(),
                "the refusal does not remove the binding that already existed");
    }

    @Test
    void anAccountWithNoMembershipHasNoTenantToOpen() {
        Users users = new Users();
        UUID alice = UUID.randomUUID();
        UserAccount account = UserAccount.local(alice, "alice", "Alice", "hash", NOW);
        users.byId.put(alice, account);
        users.byLogin.put("alice", account);
        Identities identities = new Identities();
        identities.prebind(alice, ISSUER, "subject-alice");

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> resolve(users, identities, new RecordingAudit())
                        .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", null, false), NOW));

        assertEquals(OidcLoginRejectedException.Reason.NO_TENANT, refused.reason());
    }

    @Test
    void anAccountAlreadyBoundToAnotherSubjectIsNeverMovedByAClaim() {
        Users users = new Users();
        UUID alice = users.add("alice@example.test", "Alice", Role.OBSERVER, HOME);
        Identities identities = new Identities();
        identities.byUser.put(alice + "\u0000" + ISSUER, alice);
        identities.bySubject.put(ISSUER + "\u0000old-subject", alice);

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> resolve(users, identities, new RecordingAudit())
                        .resolve(new OidcIdentity(ISSUER, "new-subject", "alice", "alice@example.test", true), NOW));

        assertEquals(OidcLoginRejectedException.Reason.BINDING_CONFLICT, refused.reason());
        assertEquals(
                alice,
                identities.findUserId(ISSUER, "old-subject").orElseThrow(),
                "the old binding is still the only one");
    }

    @Test
    void aSubjectAlreadyBoundToSomebodyElseResolvesToThatPersonNotToTheClaim() {
        Users users = new Users();
        users.add("alice", "Alice", Role.OWNER, HOME);
        UUID bob = users.add("bob", "Bob", Role.OBSERVER, HOME);
        Identities identities = new Identities();
        identities.bySubject.put(ISSUER + "\u0000shared-subject", bob);

        ResolveOidcLoginUseCase.Result result = resolve(users, identities, new RecordingAudit())
                .resolve(new OidcIdentity(ISSUER, "shared-subject", "alice", null, false), NOW);

        assertEquals(
                bob.toString(),
                result.principal().id(),
                "a bound subject names its person; the username is not a second vote");
    }

    @Test
    void aRacedFirstSignInToTheSameAccountIsSuccess() {
        Users users = new Users();
        UUID alice = users.add("alice@example.test", "Alice", Role.OBSERVER, HOME);
        Identities identities = new Identities();
        identities.raceSameAccount = true;

        ResolveOidcLoginUseCase.Result result = resolve(users, identities, new RecordingAudit())
                .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", "alice@example.test", true), NOW);

        assertEquals(alice.toString(), result.principal().id());
        assertFalse(result.newlyBound(), "the other writer made the binding; this one found it");
    }

    @Test
    void theFirstMembershipInTenantOrderIsOpened() {
        Users users = new Users();
        UUID alice = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
        users.byId.put(alice, UserAccount.local(alice, "alice", "Alice", "hash", NOW));
        users.byLogin.put("alice", users.byId.get(alice));
        users.memberships.put(
                alice,
                List.of(
                        new UserStore.Membership(OTHER, Set.of(Role.OPERATOR)),
                        new UserStore.Membership(HOME, Set.of(Role.OWNER))));
        Identities identities = new Identities();
        identities.prebind(alice, ISSUER, "subject-alice");

        ResolveOidcLoginUseCase.Result result = resolve(users, identities, new RecordingAudit())
                .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", null, false), NOW);

        assertEquals(OTHER, result.principal().tenant(), "the store's own ordering decides, not a second sort");
        assertEquals(Set.of(Role.OPERATOR), result.principal().roles());
    }

    @Test
    void oidcSkipsASuspendedMembershipAndOpensTheNextActiveOne() {
        Users users = new Users();
        UUID alice = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
        users.byId.put(alice, UserAccount.local(alice, "alice", "Alice", "hash", NOW));
        users.byLogin.put("alice", users.byId.get(alice));
        users.memberships.put(
                alice,
                List.of(
                        new UserStore.Membership(OTHER, Set.of(Role.OBSERVER)),
                        new UserStore.Membership(HOME, Set.of(Role.OBSERVER))));
        Identities identities = new Identities();
        identities.prebind(alice, ISSUER, "subject-alice");
        Tenants tenants = new Tenants();
        tenants.setStatus(OTHER, TenantStatus.SUSPENDED);

        ResolveOidcLoginUseCase.Result result = resolve(users, tenants, identities, new RecordingAudit())
                .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", null, false), NOW);

        assertEquals(HOME, result.principal().tenant());
    }

    @Test
    void oidcRefusesAnAccountWithNoActiveMembershipWithoutWritingEvidence() {
        Users users = new Users();
        UUID alice = users.add("alice", "Alice", Role.OBSERVER, HOME);
        Identities identities = new Identities();
        identities.prebind(alice, ISSUER, "subject-alice");
        RecordingAudit audit = new RecordingAudit();
        Tenants tenants = new Tenants();
        tenants.setStatus(HOME, TenantStatus.SUSPENDED);

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> resolve(users, tenants, identities, audit)
                        .resolve(new OidcIdentity(ISSUER, "subject-alice", "alice", null, false), NOW));

        assertEquals(OidcLoginRejectedException.Reason.NO_TENANT, refused.reason());
        assertEquals(0, identities.logins);
        assertEquals(alice, identities.findUserId(ISSUER, "subject-alice").orElseThrow());
        assertTrue(audit.events.isEmpty());
    }

    private static ResolveOidcLoginUseCase resolve(Users users, Identities identities, RecordingAudit audit) {
        return resolve(users, new Tenants(), identities, audit);
    }

    private static ResolveOidcLoginUseCase resolve(
            Users users, TenantStore tenants, Identities identities, RecordingAudit audit) {
        return new ResolveOidcLoginUseCase(users, tenants, identities, audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private static final class Tenants implements TenantStore {

        private final Map<TenantId, TenantStatus> statuses = new HashMap<>();

        @Override
        public void create(TenantId tenant, String displayName, Instant at) {}

        @Override
        public Optional<String> displayNameOf(TenantId tenant) {
            return Optional.empty();
        }

        @Override
        public TenantStatus statusOf(TenantId tenant) {
            return statuses.getOrDefault(tenant, TenantStatus.ACTIVE);
        }

        @Override
        public void setStatus(TenantId tenant, TenantStatus status) {
            statuses.put(tenant, status);
        }
    }

    private static final class Users implements UserStore {

        private final Map<String, UserAccount> byLogin = new HashMap<>();
        private final Map<UUID, UserAccount> byId = new HashMap<>();
        private final Map<UUID, List<Membership>> memberships = new HashMap<>();

        UUID add(String login, String display, Role role, TenantId tenant) {
            UUID id = UUID.randomUUID();
            UserAccount account = UserAccount.local(id, login, display, "hash", NOW);
            byId.put(id, account);
            byLogin.put(login, account);
            if (role != null && tenant != null) {
                memberships.put(id, List.of(new Membership(tenant, Set.of(role))));
            }
            return id;
        }

        void disable(UUID id) {
            UserAccount current = byId.get(id);
            byId.put(
                    id,
                    new UserAccount(
                            current.id(),
                            current.loginName(),
                            current.displayName(),
                            current.passwordHash(),
                            current.origin(),
                            UserAccount.Status.DISABLED,
                            current.passwordChangeRequired(),
                            current.createdAt()));
            byLogin.put(current.loginName(), byId.get(id));
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            byId.put(account.id(), account);
            byLogin.put(account.loginName(), account);
            memberships.put(account.id(), List.of(new Membership(homeTenant, roles)));
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            return Optional.ofNullable(byLogin.get(loginName));
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return Optional.ofNullable(byId.get(id));
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            return membershipsOf(userId).stream()
                    .filter(membership -> membership.tenant().equals(tenant))
                    .findFirst()
                    .map(Membership::roles)
                    .orElse(Set.of());
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Membership> membershipsOf(UUID userId) {
            return memberships.getOrDefault(userId, List.of());
        }

        @Override
        public List<TenantMember> membersIn(TenantId tenant) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void reinstate(UUID userId, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean hasAnyUser() {
            return !byId.isEmpty();
        }
    }

    private static final class Identities implements OidcIdentityStore {

        private final Map<String, UUID> bySubject = new HashMap<>();
        private final Map<String, UUID> byUser = new HashMap<>();
        private boolean raceSameAccount;
        private int logins;

        void prebind(UUID userId, String issuer, String subject) {
            bySubject.put(issuer + "\u0000" + subject, userId);
            byUser.put(userId + "\u0000" + issuer, userId);
        }

        @Override
        public Optional<UUID> findUserId(String issuer, String subject) {
            return Optional.ofNullable(bySubject.get(issuer + "\u0000" + subject));
        }

        @Override
        public boolean bindIfAbsent(UUID userId, String issuer, String subject, String email, Instant at) {
            String subjectKey = issuer + "\u0000" + subject;
            String userKey = userId + "\u0000" + issuer;
            if (raceSameAccount) {
                bySubject.put(subjectKey, userId);
                return false;
            }
            if (bySubject.containsKey(subjectKey) || byUser.containsKey(userKey)) {
                return false;
            }
            bySubject.put(subjectKey, userId);
            byUser.put(userKey, userId);
            return true;
        }

        @Override
        public void recordLogin(UUID userId, String issuer, String subject, String email, Instant at) {
            logins++;
        }

        @Override
        public boolean unbind(UUID userId, String issuer) {
            String prefix = issuer + "\u0000";
            List<String> bound = bySubject.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith(prefix)
                            && entry.getValue().equals(userId))
                    .map(Map.Entry::getKey)
                    .toList();
            bound.forEach(bySubject::remove);
            return byUser.remove(userId + "\u0000" + issuer) != null;
        }
    }
}
