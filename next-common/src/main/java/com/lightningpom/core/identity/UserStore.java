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
package com.lightningpom.core.identity;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface UserStore {

    /**
     * The one sentence every route that acts on <em>somebody else's</em> account uses when the named id is not
     * one they may act on — whether that id is absent entirely or belongs to a tenant the caller is not
     * standing in.
     *
     * <p>One wording rather than two, and one answer rather than two: accounts are global while rosters are
     * per-tenant, so wording that differs between "no such account" and "not one of yours" would answer the
     * question this delivery refuses to answer — does this id exist somewhere I cannot see. Both flows that
     * reach this bound quote this sentence.
     */
    String NOT_IN_THIS_TENANT =
            "you can only act on the account of a person who holds a role in the tenant " + "you are standing in";

    /**
     * Fails when the login name is taken. Login names are globally unique because authentication
     * resolves a person before any tenant is known.
     */
    void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at);

    Optional<UserAccount> findByLogin(String loginName);

    Optional<UserAccount> findById(UUID id);

    /**
     * The accounts among these ids, in one read. Ids with no account row are simply absent from the answer:
     * "absent" is not a fact a keyed answer can carry without inventing an {@code Optional} around a value
     * that does not exist, and a caller that cares can compare the keys with what it asked for.
     *
     * <p>One account lookup per row is how a report on a page of former members turns into a query per
     * person. The default walks {@link #findById} so a test double stays correct; the JDBC adapter answers the
     * whole set in one {@code IN} statement, which is what this method exists for.
     */
    default Map<UUID, UserAccount> findByIds(List<UUID> ids) {
        Objects.requireNonNull(ids, "ids");
        Map<UUID, UserAccount> found = new LinkedHashMap<>();
        for (UUID id : ids) {
            findById(id).ifPresent(account -> found.put(account.id(), account));
        }
        return Map.copyOf(found);
    }

    Set<Role> rolesOf(UUID userId, TenantId tenant);

    /**
     * Which of these people hold at least one role in one tenant, in one read.
     *
     * <p>The batch question {@link #rolesOf} cannot answer cheaply: one read per person is how a page becomes
     * a query per row. The answer carries ids rather than role sets because holding any role is the fact being
     * asked about; a caller that needs the sets keeps reading {@link #rolesOf}. Tenant scoping is
     * {@link #rolesOf}'s: nothing is said about roles held in another tenant. The default walks
     * {@link #rolesOf}; the JDBC adapter answers the whole set in one statement.
     */
    default Set<UUID> membersAmong(TenantId tenant, List<UUID> userIds) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(userIds, "userIds");
        Set<UUID> members = new LinkedHashSet<>();
        for (UUID userId : userIds) {
            if (!rolesOf(userId, tenant).isEmpty()) {
                members.add(userId);
            }
        }
        return Set.copyOf(members);
    }

    /**
     * Adds roles for a person who already exists, in a tenant they may already hold other roles in.
     *
     * <p>Roles are unioned rather than replaced, and adding a role the row already holds is a no-op rather
     * than an error: a retried request must not be able to take a role away, and "who may be in this tenant"
     * is a question with no ordering in it.
     */
    void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at);

    /**
     * Removes the named roles from a person in a tenant, <em>unless</em> that would leave the tenant with no
     * owner who can still sign in. Returns the number of membership rows deleted, and <b>{@code 0} together with
     * the caller having held OWNER means the engine refused</b>. Nothing is deleted when the owner row is
     * refused: an operation that removed the observer role and then said "not allowed to remove owner" would
     * have applied half of a request the tenant cannot recover from.
     *
     * <p>Same invariant, and the same shape, as {@link #suspendUnlessLastActiveOwner}: a read followed by a
     * decision cannot be repaired (see that method on why the transaction's snapshot makes repair impossible),
     * and a tenant that loses its last owner cannot add one back — including to whoever did it — so the
     * guarantee belongs in the statement that removes the row. Roles the person does not hold are ignored
     * here; refusing a revoke that names nothing is the use case's decision about what an operator meant, and
     * the port cannot tell a typo from a typo.
     *
     * <p>Only {@code OWNER} removal is conditional: taking away the last OBSERVER or OPERATOR cannot lock a
     * tenant out. <b>There is deliberately no owner-counting method on this port</b> — an API shaped like a
     * gate gets used as a gate, and the count is the wrong question anyway because a suspended owner is not a
     * successor. {@link #membersIn} reports the status and is the instrument to read instead.
     */
    int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at);

    /**
     * Every tenant this person holds a role in, and which roles. Ordered by tenant id so a list a person
     * reads twice looks the same twice — the table has no natural "first" tenant, and a random order would
     * read as one.
     *
     * <p>This is the only tenant list anybody is ever shown, and it is keyed by the caller's own user id
     * because "who else is in tenant B" is a different question with a different permission — and a login form
     * that could ask it about someone else would hand out the one enumeration result this design refuses.
     */
    List<Membership> membershipsOf(UUID userId);

    /**
     * One page of the caller's own memberships. The table holds one row per (tenant, role), so a page
     * has to cut on distinct tenants; the default slices {@link #membershipsOf}, the JDBC adapter pages in
     * the database.
     *
     * <p>The optional {@code query} narrows to a case-insensitive fragment of the tenant display name. The
     * default implementation has no name source - memberships are ids and roles - and ignores it; every
     * storage-backed implementation that carries names filters in SQL (see {@code JdbcUserStore}). A blank
     * query is always the unfiltered page.
     */
    default PageResult<Membership> pageMembershipsOf(UUID userId, PageRequest request, String query) {
        List<Membership> all = membershipsOf(userId);
        int from = (int) Math.min(request.offset(), all.size());
        int to = Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }

    /**
     * Every person holding a role in one tenant, with the roles they hold there.
     *
     * <p>Deliberately narrower than "list the accounts": accounts are global, membership rows are not, so what
     * comes back is bounded by the tenant the caller is standing in. It exists because granting and revoking
     * are keyed by a user id nothing else would show — an endpoint callable only with a value from an earlier
     * response is not an endpoint anybody operates.
     *
     * <p>Ordered by login name, then role, so the same call twice reads the same; a member list that jumbles
     * between reloads is how an operator ends up trusting the row they saw first. Never the password hash: a
     * projection exists so the caller does not have to decide which fields to strip.
     */
    List<TenantMember> membersIn(TenantId tenant);

    /**
     * One page of the member roster for a caller's row scope. SELF means the caller's own membership
     * row, so the owner column is the member id. The roster is one row per (member, role), so the JDBC
     * adapter pages on distinct members and reads that page's roles afterwards; the default slices
     * {@link #membersIn}, which is already ordered by login name.
     */
    default PageResult<TenantMember> pageMembersIn(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        List<TenantMember> visible = membersIn(tenant).stream()
                .filter(member -> scope.allows(member.userId(), member.userId().toString(), callerId))
                .toList();
        int from = (int) Math.min(request.offset(), visible.size());
        int to = Math.min(from + request.size(), visible.size());
        return PageResult.of(visible.subList(from, to), visible.size(), request);
    }

    /**
     * One person as a tenant sees them: who they are, what they may do here, whether their account is still
     * live, and whether they are still using a password somebody else chose. The last two are there because an
     * operator needs to see both before revoking: a policy one can enforce but not observe is a policy one can
     * only discover by watching people get refused.
     */
    record TenantMember(
            UUID userId,
            String loginName,
            String displayName,
            Set<Role> roles,
            UserAccount.Status status,
            boolean passwordChangeRequired,
            boolean mfaEnrolled) {

        public TenantMember {
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(loginName, "loginName");
            Objects.requireNonNull(status, "status");
            roles = Set.copyOf(roles);
        }
    }

    /**
     * Replaces one account's password hash.
     *
     * <p>By id, not by login name: the caller of the only route that reaches this has already proved which
     * account they are, so a successfully authenticated request cannot name somebody else's credential. Accounts
     * are global and this writes a global row; the record of the change is not — it lands in the caller's
     * tenant chain.
     *
     * <p>Nothing here knows about password policy, the current secret, or hashing cost: the port's job is
     * "store this hash", and a second caller that skipped the use case would also be skipping the checks.
     *
     * <p>It also lifts {@code passwordChangeRequired}, because that flag asks "is the current secret one this
     * person chose?" and a completed rotation answers yes. A secret chosen by somebody <em>else</em> answers
     * "not yet", so that write is {@link #updatePasswordRequiringRotation} — two names for two opposite
     * answers, because a single method with a flag is one a caller will pass the wrong flag to.
     */
    void updatePassword(UUID userId, String passwordHash, Instant at);

    /**
     * Stores a secret that somebody else chose, and marks the account as still owing a change.
     *
     * <p>The two writes are one statement on purpose. A reset that stored the hash and left the requirement
     * lifted would leave an account signing in with a password a third party knows, and no gate telling it to
     * stop; a reset that needed a second call is the same failure waiting for the caller who forgets it — which
     * is why this is a separate method rather than {@code updatePassword} plus a boolean.
     *
     * <p>By id, and the id may name somebody the caller does not stand next to in the session: that is the
     * shape of this route, and the use case in front of it must answer "is this person mine to reset" before
     * reaching here. Nothing in this method does — it writes a global row for whoever asks. No session is
     * signed out either, so the person being rescued keeps a browser session until it logs in again.
     */
    void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at);

    /**
     * Suspends an account <em>unless</em> doing so would leave some tenant it owns with no owner who can still
     * sign in. The number of rows written is returned, and <b>{@code 0} is the refusal</b> — the caller checks
     * nothing else before treating it as one.
     *
     * <p>The condition lives inside the write because no read can be made to do this job. The delivery runs on
     * MySQL's default REPEATABLE READ, where a transaction's snapshot is fixed by its first plain read and is
     * <em>not</em> refreshed by any lock it later waits for, so "count, then decide" cannot be repaired by
     * moving it anywhere in the transaction; only a statement the engine evaluates against current values can
     * decide this, and an {@code UPDATE} that must read to know whether it may write is that.
     *
     * <p>Two costs come with the shape, and both are part of the contract rather than surprises:
     * <ul>
     *   <li>the subquery is wrapped in a derived table, because MySQL refuses to let a subquery name the table
     *       being updated (error 1093) while SQLite accepts it. Unwrapped, this would be one statement per
     *       engine, which is the fork the adapters have kept out so far;</li>
     *   <li>two concurrent suspensions of one shared tenant's owners can deadlock (1213) instead of one simply
     *       losing. That is the mechanism working, not failing: it is what a current read costs, it belongs to
     *       {@code RetryingUnitOfWork}, and on the retry the other writer has committed, the condition fails,
     *       and this returns {@code 0}.</li>
     * </ul>
     *
     * <p>Writes the status and nothing else — not the credential, not the roles, not the
     * {@code passwordChangeRequired} flag. A suspension that also reset a password would be the kind of quiet
     * extra that only shows up in an incident.
     */
    int suspendUnlessLastActiveOwner(UUID userId, Instant at);

    /**
     * Puts a suspended account back. Unconditional and reporting nothing, because unlike suspension there is no
     * state this could put a tenant into: reinstating only adds somebody who can sign in. That asymmetry is the
     * whole reason one counterpart returns rows and this one does not.
     *
     * <p>The credential, the roles and the rotation flag are left exactly as they were, so a person who is put
     * back still owes whatever they owed before.
     */
    void reinstate(UUID userId, Instant at);

    boolean hasAnyUser();

    /**
     * Bumps the (tenant,user) permission-snapshot version after a membership change that alters what the person
     * may do in that tenant. Called inside the same unit of work as the change; stores without the version
     * column stay silent.
     */
    default void bumpPermissionVersion(TenantId tenant, UUID userId) {
        // no storage for the version here
    }

    /**
     * One tenant's answer about one person: the tenant, and every role held there. A person with two rows in
     * one tenant appears once, with both roles unioned — that is what {@code rolesOf} already does, and a
     * list that disagreed with the Principal built from it would be two definitions of the same thing.
     */
    record Membership(TenantId tenant, Set<Role> roles) {

        public Membership {
            Objects.requireNonNull(tenant, "tenant");
            roles = Set.copyOf(roles);
        }
    }
}
