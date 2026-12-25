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
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantAlreadyExistsException;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleEscalationException;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.identity.core.identity.AccountPolicy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The three tenant-entry use cases against in-memory stores, where each one's own refusal can be named.
 *
 * <p>The HTTP behaviour lives in {@code TenantApiTest}; what belongs here is the sharper edge — <em>which</em>
 * tenant a grant is allowed in, whose tenant a founding event is filed under, and what happens when a session
 * claims a tenant it holds no role in. Those are decisions, and a decision asserted only through a controller is
 * a decision that can move without anything noticing.
 */
class TenantEntryUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-02T09:00:00Z");
    private static final TenantId HOME = TenantId.STANDALONE;

    @Test
    void selectingATenantHoldsTheRolesOfThatTenantAndNotTheOnesItCameWith() {
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.grant(person, HOME, Set.of(Role.OWNER));
        users.grant(person, Users.ABROAD, Set.of(Role.OBSERVER));
        RecordingAudit audit = new RecordingAudit();
        Principal caller = new Principal(person.toString(), HOME, Set.of(Role.OWNER));

        Principal moved = new SelectTenantUseCase(users, new Tenants(), audit, NoTransactionUnitOfWork.INSTANCE)
                .select(caller, Users.ABROAD, NOW);

        assertEquals(Users.ABROAD, moved.tenant());
        assertEquals(
                Set.of(Role.OBSERVER),
                moved.roles(),
                "the roles come from the tenant entered, so a switch cannot smuggle the home tenant's power");
        assertEquals(person.toString(), moved.id(), "the person is never re-read from the request");
        assertEquals(1, audit.events.size());
        assertEquals(Users.ABROAD, audit.events.getFirst().tenant(), "the switch is evidence in the tenant entered");
        assertTrue(
                audit.events.getFirst().detail().contains("from=" + HOME),
                audit.events.getFirst().detail());
    }

    @Test
    void selectingATenantWithNoRoleInItIsRefusedAndNotRecorded() {
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.grant(person, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();

        AuthorizationException refused = assertThrows(
                AuthorizationException.class,
                () -> new SelectTenantUseCase(users, new Tenants(), audit, NoTransactionUnitOfWork.INSTANCE)
                        .select(new Principal(person.toString(), HOME, Set.of(Role.OWNER)), Users.ABROAD, NOW));

        assertTrue(refused.getMessage().contains("no role"), refused.getMessage());
        assertTrue(audit.events.isEmpty(), "a refusal is not a fact about the tenant it tried to name");
    }

    @Test
    void selectingASuspendedTenantIsRefusedAndNotRecorded() {
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.grant(person, HOME, Set.of(Role.OWNER));
        users.grant(person, Users.ABROAD, Set.of(Role.OBSERVER));
        Tenants tenants = new Tenants();
        tenants.setStatus(Users.ABROAD, TenantStatus.SUSPENDED);
        RecordingAudit audit = new RecordingAudit();

        AuthorizationException refused = assertThrows(
                AuthorizationException.class,
                () -> new SelectTenantUseCase(users, tenants, audit, NoTransactionUnitOfWork.INSTANCE)
                        .select(new Principal(person.toString(), HOME, Set.of(Role.OWNER)), Users.ABROAD, NOW));

        assertTrue(refused.getMessage().contains("no role"), refused.getMessage());
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aGrantAddsOnlyToTheTenantTheCallerStandsInAndUnionsWhatIsThere() {
        UUID admin = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.add(person);
        users.grant(person, HOME, Set.of(Role.OPERATOR));
        users.grant(admin, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();
        Principal caller = new Principal(admin.toString(), HOME, Set.of(Role.OWNER));

        new GrantMembershipUseCase(users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                .grant(caller, person.toString(), null, Set.of(Role.OBSERVER), NOW);

        assertEquals(
                Set.of(Role.OPERATOR, Role.OBSERVER),
                users.rolesOf(person, HOME),
                "roles are added, never replaced — this endpoint cannot take anything away");
        assertEquals(GrantMembershipUseCase.ACTION, audit.events.getFirst().action());
        assertEquals(AuditTargets.USER + person, audit.events.getFirst().target());

        // Standing in another tenant, the same call adds to *that* tenant and not the one left behind: the
        // tenant a grant applies to is the session's current one, which is why the endpoint has no tenant in
        // its path and why this use case takes no tenant argument.
        users.grant(admin, Users.ABROAD, Set.of(Role.OWNER));
        new GrantMembershipUseCase(users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                .grant(
                        new Principal(admin.toString(), Users.ABROAD, Set.of(Role.OWNER)),
                        person.toString(),
                        null,
                        Set.of(Role.OBSERVER),
                        NOW);
        assertEquals(Set.of(Role.OBSERVER), users.rolesOf(person, Users.ABROAD));
        assertEquals(
                Set.of(Role.OPERATOR, Role.OBSERVER),
                users.rolesOf(person, HOME),
                "the earlier tenant is untouched by a grant made in the later one");
    }

    @Test
    void aLimitedMembershipManagerCannotGrantOwner() {
        UUID admin = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.add(person);
        users.grant(admin, HOME, Set.of(Role.OWNER));
        PermissionContext.set(managerSnapshot());

        assertThrows(
                RoleEscalationException.class,
                () -> new GrantMembershipUseCase(
                                users,
                                new RecordingAudit(),
                                NoTransactionUnitOfWork.INSTANCE,
                                new RecordingSessionRegistry())
                        .grant(
                                new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                                person.toString(),
                                null,
                                Set.of(Role.OWNER),
                                NOW));
        assertTrue(users.rolesOf(person, HOME).isEmpty());
    }

    @AfterEach
    void clearPermissions() {
        PermissionContext.clear();
    }

    @Test
    void aGrantEndsTheSessionsOpenedWithTheOldRoles() {
        UUID admin = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.add(person);
        users.grant(person, HOME, Set.of(Role.OPERATOR));
        users.grant(admin, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        String digest = SessionTokens.digestOf("grant-session");
        sessions.register(UUID.randomUUID(), person, HOME, digest, NOW);

        new GrantMembershipUseCase(users, audit, NoTransactionUnitOfWork.INSTANCE, sessions)
                .grant(
                        new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                        person.toString(),
                        null,
                        Set.of(Role.OBSERVER),
                        NOW);

        assertFalse(
                sessions.hasRow(digest),
                "a session that kept the old role set would make the grant true only at the next login");
        assertTrue(
                audit.events.getFirst().detail().contains("signedOut=true"),
                audit.events.getFirst().detail());
    }

    @Test
    void aRevokeEndsOnlyTheSessionsInTheTenantItChanged() {
        UUID admin = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.grant(person, HOME, Set.of(Role.OPERATOR, Role.OBSERVER));
        users.grant(person, Users.ABROAD, Set.of(Role.OBSERVER));
        users.grant(admin, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        String homeDigest = SessionTokens.digestOf("home-session");
        String abroadDigest = SessionTokens.digestOf("abroad-session");
        sessions.register(UUID.randomUUID(), person, HOME, homeDigest, NOW);
        sessions.register(UUID.randomUUID(), person, Users.ABROAD, abroadDigest, NOW);

        new RevokeMembershipUseCase(users, audit, NoTransactionUnitOfWork.INSTANCE, sessions)
                .revoke(
                        new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                        person.toString(),
                        Set.of(Role.OBSERVER),
                        NOW);

        assertFalse(sessions.hasRow(homeDigest), "the session whose Principal held the removed role is gone");
        assertTrue(
                sessions.hasRow(abroadDigest),
                "another tenant's session never held this role, so it is not collateral");
        assertTrue(
                audit.events.getFirst().detail().contains("count=1"),
                audit.events.getFirst().detail());
    }

    @Test
    void anOperatorCannotGrantAndAnEmptyRoleSetIsNotAMembership() {
        UUID admin = UUID.randomUUID();
        UUID operator = UUID.randomUUID();
        Users users = new Users();
        users.add(admin);
        users.add(operator);
        RecordingAudit audit = new RecordingAudit();

        assertThrows(
                AuthorizationException.class,
                () -> new GrantMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .grant(
                                new Principal(operator.toString(), HOME, Set.of(Role.OPERATOR)),
                                admin.toString(),
                                null,
                                Set.of(Role.OWNER),
                                NOW));

        assertThrows(
                AuthorizationException.class,
                () -> new GrantMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .grant(
                                new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                                operator.toString(),
                                null,
                                Set.of(),
                                NOW));
        assertTrue(audit.events.isEmpty(), "neither refusal reached the chain");
    }

    @Test
    void aGrantForAnUnknownAccountIsRefusedBeforeAnythingIsWritten() {
        UUID admin = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();

        assertThrows(
                IllegalArgumentException.class,
                () -> new GrantMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .grant(
                                new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                                UUID.randomUUID().toString(),
                                null,
                                Set.of(Role.OBSERVER),
                                NOW));
        assertTrue(audit.events.isEmpty());
    }

    /**
     * The login name is the id source a tenant has no read for. An account that has never held a role
     * here is invisible to every roster this delivery offers, so the owner names it instead.
     */
    @Test
    void aLoginNameFindsAnAccountTheCallerCannotSeeFromHere() {
        UUID admin = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        users.add(person, "abroad_person");
        RecordingAudit audit = new RecordingAudit();

        new GrantMembershipUseCase(users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                .grant(
                        new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                        null,
                        "abroad_person",
                        Set.of(Role.OBSERVER),
                        NOW);

        assertEquals(Set.of(Role.OBSERVER), users.rolesOf(person, HOME));
        assertEquals(1, audit.events.size());
    }

    @Test
    void namingBothAnIdAndALoginNameOrNeitherIsRefused() {
        UUID admin = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();

        IllegalArgumentException twoNames = assertThrows(
                IllegalArgumentException.class,
                () -> new GrantMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .grant(
                                new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                                admin.toString(),
                                "screen_name",
                                Set.of(Role.OBSERVER),
                                NOW),
                "two names for one person is a question about which one won, and this route does not ask it");
        assertTrue(twoNames.getMessage().contains("exactly one"), twoNames.getMessage());
        IllegalArgumentException noName = assertThrows(
                IllegalArgumentException.class,
                () -> new GrantMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .grant(
                                new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                                null,
                                null,
                                Set.of(Role.OBSERVER),
                                NOW));
        assertTrue(noName.getMessage().contains("exactly one"), noName.getMessage());
        assertTrue(audit.events.isEmpty(), "neither refusal reached the chain");
    }

    @Test
    void anUnknownLoginNameIsRefusedBeforeAnythingIsWritten() {
        UUID admin = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> new GrantMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .grant(
                                new Principal(admin.toString(), HOME, Set.of(Role.OWNER)),
                                null,
                                "nobody_here",
                                Set.of(Role.OBSERVER),
                                NOW));
        assertTrue(refused.getMessage().contains("login name"), refused.getMessage());
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aRevokeTakesOnlyTheRolesItNamesAndRecordsWhatRemains() {
        UUID admin = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.grant(person, HOME, Set.of(Role.OPERATOR, Role.OBSERVER));
        users.grant(admin, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();
        Principal caller = new Principal(admin.toString(), HOME, Set.of(Role.OWNER));

        new RevokeMembershipUseCase(users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                .revoke(caller, person.toString(), Set.of(Role.OBSERVER), NOW);

        assertEquals(
                Set.of(Role.OPERATOR),
                users.rolesOf(person, HOME),
                "the roles nobody named stay exactly where they were");
        assertEquals(RevokeMembershipUseCase.ACTION, audit.events.getFirst().action());
        assertEquals(AuditTargets.USER + person, audit.events.getFirst().target());
        // The former-members read finds a removed person by stripping this exact prefix off this exact
        // target and parsing what is left as an id. Nothing else in the build ties those two halves together:
        // a writer that reworded its prefix would not fail anything - it would quietly lose people from a list
        // whose whole purpose is to be reversible. So the claim is spelled here, on the revoke write.
        assertEquals(
                person,
                UUID.fromString(audit.events.getFirst().target().substring(AuditTargets.USER.length())),
                "the list of people who left is keyed by what this write put in the target, so the two halves"
                        + " have to agree by construction rather than by somebody remembering");
        assertTrue(
                audit.events.getFirst().detail().contains("still_holds=[OPERATOR]"),
                audit.events.getFirst().detail());
    }

    /**
     * The invariant the permission check cannot express: an owner is allowed to manage membership, and doing
     * so to the last owner of a tenant takes away the only role that can ever add one back.
     */
    @Test
    void theLastOwnerSteppingDownIsRefusedBecauseNobodyCouldAddOneBack() {
        UUID sole = UUID.randomUUID();
        Users users = new Users();
        users.grant(sole, HOME, Set.of(Role.OWNER, Role.OPERATOR));
        RecordingAudit audit = new RecordingAudit();

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> new RevokeMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .revoke(
                                new Principal(sole.toString(), HOME, Set.of(Role.OWNER)),
                                sole.toString(),
                                Set.of(Role.OWNER),
                                NOW));
        assertTrue(refused.getMessage().contains("last owner"), refused.getMessage());
        assertEquals(Set.of(Role.OWNER, Role.OPERATOR), users.rolesOf(sole, HOME), "a refusal writes nothing");
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void anOwnerCanStepDownWhileAnotherOwnerRemains() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Users users = new Users();
        users.grant(first, HOME, Set.of(Role.OWNER));
        users.grant(second, HOME, Set.of(Role.OWNER, Role.OPERATOR));
        RecordingAudit audit = new RecordingAudit();

        new RevokeMembershipUseCase(users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                .revoke(
                        new Principal(first.toString(), HOME, Set.of(Role.OWNER)),
                        second.toString(),
                        Set.of(Role.OWNER),
                        NOW);

        assertEquals(Set.of(Role.OPERATOR), users.rolesOf(second, HOME));
        assertEquals(
                Set.of(Role.OWNER), users.rolesOf(first, HOME), "the tenant keeps somebody who can still manage it");
    }

    @Test
    void revokingARoleTheMemberNeverHeldIsRefusedRatherThanReportedAsDone() {
        UUID admin = UUID.randomUUID();
        UUID person = UUID.randomUUID();
        Users users = new Users();
        users.grant(person, HOME, Set.of(Role.OBSERVER));
        users.grant(admin, HOME, Set.of(Role.OWNER));
        RecordingAudit audit = new RecordingAudit();
        Principal caller = new Principal(admin.toString(), HOME, Set.of(Role.OWNER));

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> new RevokeMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .revoke(caller, person.toString(), Set.of(Role.OPERATOR), NOW));
        assertTrue(refused.getMessage().contains("holds none"), refused.getMessage());
        assertEquals(Set.of(Role.OBSERVER), users.rolesOf(person, HOME));
        assertTrue(audit.events.isEmpty(), "a silent success here is how a permission meant to be gone stays");

        assertThrows(
                IllegalArgumentException.class,
                () -> new RevokeMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .revoke(caller, person.toString(), Set.of(), NOW));
    }

    @Test
    void anOperatorCannotRevokeWhatOnlyAnOwnerMayDecide() {
        UUID admin = UUID.randomUUID();
        UUID operator = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER, Role.OPERATOR));
        users.grant(operator, HOME, Set.of(Role.OPERATOR));
        RecordingAudit audit = new RecordingAudit();

        assertThrows(
                AuthorizationException.class,
                () -> new RevokeMembershipUseCase(
                                users, audit, NoTransactionUnitOfWork.INSTANCE, new RecordingSessionRegistry())
                        .revoke(
                                new Principal(operator.toString(), HOME, Set.of(Role.OPERATOR)),
                                admin.toString(),
                                Set.of(Role.OWNER),
                                NOW));
        assertEquals(
                Set.of(Role.OWNER, Role.OPERATOR),
                users.rolesOf(admin, HOME),
                "the refusal reached neither the roles nor the chain");
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void foundingATenantOwnsItAndItsChainStartsWithThatEvent() {
        UUID admin = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        Tenants tenants = new Tenants();
        RecordingAudit audit = new RecordingAudit();

        TenantId created = new CreateTenantUseCase(tenants, users, audit, NoTransactionUnitOfWork.INSTANCE)
                .create(new Principal(admin.toString(), HOME, Set.of(Role.OWNER)), "  plant one  ", NOW);

        assertEquals("plant one", tenants.names.get(created), "the name is trimmed, not stored with its padding");
        assertEquals(
                Set.of(Role.OWNER),
                users.rolesOf(admin, created),
                "the founder is the only member, and holds the one role that makes the tenant reachable");
        assertEquals(1, audit.events.size());
        AuditEvent founded = audit.events.getFirst();
        assertEquals(created, founded.tenant(), "the founding event is the first link of its own chain");
        assertEquals(CreateTenantUseCase.ACTION, founded.action());
        assertTrue(founded.detail().contains("name=plant one"), founded.detail());
    }

    @Test
    void aTenantWithoutANameIsNotATenantAndAnObserverCannotFoundOne() {
        UUID admin = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        users.grant(viewer, HOME, Set.of(Role.OBSERVER));
        RecordingAudit audit = new RecordingAudit();
        CreateTenantUseCase create =
                new CreateTenantUseCase(new Tenants(), users, audit, NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(new Principal(admin.toString(), HOME, Set.of(Role.OWNER)), "   ", NOW));
        assertThrows(
                AuthorizationException.class,
                () -> create.create(new Principal(viewer.toString(), HOME, Set.of(Role.OBSERVER)), "nope", NOW));
        assertTrue(
                audit.events.isEmpty(), "a nameless tenant and an observer both refused before anything was written");
    }

    /**
     * {@code tenant.display_name} is VARCHAR(128) in both dialects and this bound was the only display-name
     * refusal in the tree — written but never exercised, until the same rule reached the account
     * door and measured what the engine does to an over-long name (it refuses the row and the chain event with
     * it, on MySQL; stores it whole, on SQLite).
     */
    @Test
    void aTenantNameLongerThanTheColumnIsRefusedBeforeAnythingIsWritten() {
        UUID admin = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        Tenants tenants = new Tenants();
        RecordingAudit audit = new RecordingAudit();
        CreateTenantUseCase create = new CreateTenantUseCase(tenants, users, audit, NoTransactionUnitOfWork.INSTANCE);
        String longName = "n".repeat(AccountPolicy.MAX_DISPLAY_NAME_CHARS + 1);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> create.create(new Principal(admin.toString(), HOME, Set.of(Role.OWNER)), longName, NOW));
        assertTrue(
                refused.getMessage().contains(String.valueOf(AccountPolicy.MAX_DISPLAY_NAME_CHARS)),
                "the refusal names the bar it enforced: " + refused.getMessage());
        assertTrue(
                refused.getMessage().contains("got " + longName.length()),
                "and says how far over it the caller was: " + refused.getMessage());
        assertTrue(tenants.names.isEmpty(), "a refused founding creates no tenant");
        assertTrue(audit.events.isEmpty(), "and no founding event for a tenant that does not exist");
        assertEquals(
                Set.of(HOME),
                users.grants.get(admin).keySet(),
                "and the founder was not made an OWNER of a tenant that was never opened");
    }

    @Test
    void aReusedTenantIdIsRefusedRatherThanOverwritten() {
        UUID admin = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        Tenants tenants = new Tenants();
        tenants.names.put(Users.ABROAD, "already here");

        assertThrows(TenantAlreadyExistsException.class, () -> tenants.create(Users.ABROAD, "second meaning", NOW));
    }

    /** The list a person can only ever ask about themselves, and what each row is called. */
    @Test
    void theOwnTenantListIsTheCallersAndNothingElse() {
        UUID admin = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Users users = new Users();
        users.grant(admin, HOME, Set.of(Role.OWNER));
        users.grant(admin, Users.ABROAD, Set.of(Role.OBSERVER));
        users.grant(other, HOME, Set.of(Role.OPERATOR));
        Tenants tenants = new Tenants();
        tenants.names.put(Users.ABROAD, "the other place");

        List<ListOwnTenantsUseCase.TenantListing> rows = new ListOwnTenantsUseCase(users, tenants)
                .page(new Principal(admin.toString(), HOME, Set.of(Role.OWNER)), PageRequest.of(1, 20), "")
                .records();

        assertEquals(2, rows.size(), "both tenants the caller holds a role in, and no one else's");
        assertTrue(
                rows.stream()
                        .anyMatch(row -> row.membership().tenant().equals(Users.ABROAD)
                                && row.membership().roles().equals(Set.of(Role.OBSERVER))
                                && row.displayName().equals(Optional.of("the other place"))),
                "the row whose tenant has a registered name does not carry it: " + rows);
        assertTrue(
                rows.stream()
                        .anyMatch(row -> row.membership().tenant().equals(HOME)
                                && row.displayName().isEmpty()),
                "a tenant the registry has no row for is answered with an invented label - the bootstrapped one has"
                        + " never been called anything, and empty is the answer that says so");
    }

    private static PermissionSnapshot managerSnapshot() {
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(Set.of(Action.MANAGE_MEMBERSHIP), Set.of(), Set.of(), scopes, false, List.of());
    }

    private static final class Users implements UserStore {

        static final TenantId ABROAD = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000ab"));

        private final Map<UUID, Map<TenantId, Set<Role>>> grants = new HashMap<>();
        private final List<UUID> accounts = new ArrayList<>();
        private final Map<String, UserAccount> byLogin = new HashMap<>();

        void add(UUID id) {
            accounts.add(id);
        }

        void add(UUID id, String loginName) {
            accounts.add(id);
            byLogin.put(loginName, UserAccount.local(id, loginName, loginName, "x", NOW));
        }

        void grant(UUID id, TenantId tenant, Set<Role> roles) {
            accounts.add(id);
            grants.computeIfAbsent(id, key -> new HashMap<>()).put(tenant, roles);
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            grant(account.id(), homeTenant, roles);
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            return Optional.ofNullable(byLogin.get(loginName));
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return accounts.contains(id)
                    ? Optional.of(UserAccount.local(id, "u-" + id, "U", "hash", NOW))
                    : Optional.empty();
        }

        /**
         * This fake keeps no password hashes at all, so a rotation is recorded rather than applied — visible
         * to a future test instead of looking like it worked.
         */
        final Map<UUID, String> rotated = new HashMap<>();

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            rotated.put(userId, passwordHash);
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("not what this class is about");
        }

        @Override
        public List<UserStore.TenantMember> membersIn(TenantId tenant) {
            return grants.entrySet().stream()
                    .filter(entry -> entry.getValue().containsKey(tenant))
                    .sorted(Map.Entry.comparingByKey())
                    .map(entry -> new UserStore.TenantMember(
                            entry.getKey(),
                            "u-" + entry.getKey(),
                            "U",
                            entry.getValue().get(tenant),
                            UserAccount.Status.ACTIVE,
                            false,
                            false))
                    .toList();
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            return grants.getOrDefault(userId, Map.of()).getOrDefault(tenant, Set.of());
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            grants.computeIfAbsent(userId, key -> new HashMap<>()).merge(tenant, roles, (held, added) -> {
                var union = new HashSet<>(held);
                union.addAll(added);
                return Set.copyOf(union);
            });
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            Set<Role> held = grants.getOrDefault(userId, new HashMap<>()).getOrDefault(tenant, Set.of());
            // Mirrors the condition the production statement carries: nobody is removed at all when this would
            // leave the tenant without an owner, so the use case's refusal path is exercised rather than
            // described. Every person this fake knows about is active.
            if (roles.contains(Role.OWNER) && held.contains(Role.OWNER) && ownersOf(tenant) <= 1) {
                return 0;
            }
            grants.getOrDefault(userId, new HashMap<>())
                    .computeIfPresent(
                            tenant,
                            (key, current) -> current.stream()
                                    .filter(role -> !roles.contains(role))
                                    .collect(Collectors.toSet()));
            return (int) held.stream().filter(roles::contains).count();
        }

        private long ownersOf(TenantId tenant) {
            return grants.values().stream()
                    .filter(byTenant -> byTenant.getOrDefault(tenant, Set.of()).contains(Role.OWNER))
                    .count();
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
            return !accounts.isEmpty();
        }
    }

    private static final class Tenants implements TenantStore {

        final Map<TenantId, String> names = new HashMap<>();
        final Map<TenantId, TenantStatus> statuses = new HashMap<>();

        @Override
        public void create(TenantId tenant, String displayName, Instant at) {
            if (names.putIfAbsent(tenant, displayName) != null) {
                throw new TenantAlreadyExistsException(tenant);
            }
        }

        @Override
        public Optional<String> displayNameOf(TenantId tenant) {
            return Optional.ofNullable(names.get(tenant));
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
}
