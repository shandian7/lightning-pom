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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.identity.BootstrapAdminAccount;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The trail an account can see about itself, and the only audit read that needs no permission.
 *
 * <p>When an administrator
 * replaces somebody's password, the chain records who did it and when; the account that was reset then tries to
 * read that chain and is refused with {@code PASSWORD_CHANGE_REQUIRED} - the very code the console uses to move
 * that person to the password screen. The explanation of the move is behind the thing that caused it, and the
 * roster that would turn the actor into a name is refused the same way. So the platform could answer and the
 * one person entitled to the answer could not receive it.
 *
 * <p>The scope is structural rather than a filter someone has to remember: every row returned names the caller
 * as its target, and the caller's own address on the chain is spelled two ways - one
 * was not enough. Membership and password rows carry {@code user/<caller id>}; the account-lifecycle rows that
 * answer "who handed this account its first password" ({@code identity.user.create}, {@code identity.bootstrap})
 * carry {@code user/<caller login name>}, per the "one prefix, two id spaces" note on {@link AuditTargets}. The
 * read binds one action to one id space, in both directions: a lifecycle row is this caller's only when it
 * carries the caller's login-name address, and every other row only when it carries the caller's id address -
 * matching a row against the wrong space would let an account named after another account's id, or that other
 * account itself, read a row that belongs to somebody else. The spaces themselves are disjoint by construction -
 * a login name whose shape is a canonical
 * account id is refused at creation ({@code AccountPolicy}) - and that naming rule is the second lock: the binding
 * above is the first, and it is what the read itself guarantees. Both addresses are built from the caller - there
 * is no parameter to misuse and no other account's event to reach. That is also why no {@link
 * com.lightningpom.core.security.Action} is asked here, and why this class is registered in the authorizer-exemption
 * inventory with that reason: the read cannot widen, so granting it cannot over-grant. It
 * is deliberately NOT the tenant's whole chain - one page of that carries other people's events, which is why
 * exempting {@code /api/v1/audit/tail} for an indebted session would have been the wrong fix.
 *
 * <p>The walk reads the chain from its newest end, the same direction as the audit tail: the
 * question this read exists for is "who just moved it", and a walk from the oldest end made the newest rows the
 * ones missing on a long chain. It stops at the first of three boundaries: {@code maxOwnEvents} own rows kept
 * (the screen's bound, moved here from the renderer so there is one bound and not two), {@code maxEvents} chain
 * rows walked (the defence for a chain where own rows are sparse), or the chain's beginning. {@code complete}
 * says which happened: {@code true} only when the beginning was reached, so every own row came back;
 * {@code false} means older events were not read, which is not the same answer as "none". {@code eventsRead}
 * counts the chain rows looked at, not only the ones kept. A reader who needs more raises the caps in a
 * deployment, which is the same bargain the operations summary already makes with its floors.
 *
 * <p>Names are resolved in the caller's tenant, newest event first. An actor who is no longer a known account
 * comes back with a null display name rather than a guess: "somebody whose account I cannot find" is the honest
 * sentence, and inventing one is how a retired account gets described as a current person.
 */
public final class ReadOwnAccountTrailUseCase {

    /**
     * The actions that spell their target {@code user/<login name>} — the second id space on
     * {@link AuditTargets}. The own-trail read binds one action to one id space: these rows are matched
     * only by their login-name value, every other action only by the id value, in both directions — a
     * bare-string match on either side would let an account named after another account's id (or that
     * account itself) read a row that belongs to somebody else.
     *
     * <p>An invitation belongs here because the login name is the only address the invited person has before
     * the account exists: after acceptance, their own trail has to show that somebody invited them and whether
     * the invitation was later revoked. The account's own creation event is {@code identity.invitation.accept},
     * which names the new account id and is read by the other side of the binding.
     */
    private static final Set<String> LOGIN_NAME_TARGET_ACTIONS = Set.of(
            CreateUserUseCase.ACTION,
            BootstrapAdminAccount.ACTION,
            CreateInvitationUseCase.ACTION,
            RevokeInvitationUseCase.ACTION);

    private final AuditRecorder audit;
    private final UserStore users;
    private final int pageSize;
    private final long maxEvents;
    private final int maxOwnEvents;

    public ReadOwnAccountTrailUseCase(
            AuditRecorder audit, UserStore users, int pageSize, long maxEvents, int maxOwnEvents) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        if (maxEvents < pageSize) {
            throw new IllegalArgumentException("maxEvents must at least cover one page");
        }
        if (maxOwnEvents <= 0) {
            throw new IllegalArgumentException("maxOwnEvents must be positive");
        }
        this.audit = Objects.requireNonNull(audit, "audit");
        this.users = Objects.requireNonNull(users, "users");
        this.pageSize = pageSize;
        this.maxEvents = maxEvents;
        this.maxOwnEvents = maxOwnEvents;
    }

    public OwnTrail read(Principal caller) {
        TenantId tenant = caller.tenant();
        String ownIdTarget = AuditTargets.USER + caller.id();
        // The second address is this account's login name, resolvable only through the roster - the principal
        // does not carry it. An id the roster does not know (or one that is not an id at all) keeps the first
        // address and simply never matches a lifecycle row, which is the truthful answer for an account this
        // deployment cannot describe.
        String ownLoginTarget = loginTargetOf(caller);

        List<Entry> found = new ArrayList<>();
        AuditChainWalk.Walk walk = AuditChainWalk.backward(audit, tenant, pageSize, maxEvents, page -> {
            for (AuditChainEntry entry : page) {
                String target = entry.event().target();
                // One action, one id space, in both directions: a lifecycle row is this caller's only
                // when it carries the caller's login-name address, and any other row only when it carries the
                // caller's id address. Matching a row against the wrong space would let an account named after
                // another account's id - or that other account - read a row that belongs to somebody else.
                boolean own = LOGIN_NAME_TARGET_ACTIONS.contains(entry.event().action())
                        ? target.equals(ownLoginTarget)
                        : target.equals(ownIdTarget);
                if (own && found.size() < maxOwnEvents) {
                    found.add(toEntry(entry));
                }
            }
            // The own-row bound the screen used to enforce in the renderer: older rows are not wanted once it
            // is filled, and a walk that stops here is not complete unless the page also reached the beginning.
            return found.size() >= maxOwnEvents;
        });
        boolean complete = walk.complete();
        long eventsRead = walk.eventsRead();

        List<Named> named = new ArrayList<>();
        Map<String, String> names = new HashMap<>();
        for (Entry entry : found) {
            named.add(new Named(
                    entry.seq(),
                    entry.occurredAt(),
                    entry.action(),
                    entry.detail(),
                    entry.actor(),
                    displayNameOf(entry.actor(), names)));
        }
        return new OwnTrail(List.copyOf(named), complete, eventsRead);
    }

    /** The caller's login-name address on the chain, or null when the roster cannot name them. */
    private String loginTargetOf(Principal caller) {
        final UUID callerId;
        try {
            callerId = caller.userId();
        } catch (IllegalArgumentException _) {
            // A principal whose id is not an id: the login-name address stays unset.
            return null;
        }
        return users.findById(callerId)
                .map(UserAccount::loginName)
                .map(login -> AuditTargets.USER + login)
                .orElse(null);
    }

    private static Entry toEntry(AuditChainEntry chain) {
        return new Entry(
                chain.seq(),
                chain.event().occurredAt(),
                chain.event().action(),
                chain.event().detail(),
                chain.event().actor());
    }

    /**
     * The actor column carries an account id as text. Anything unreadable - a machine-authenticated write, an
     * id from a removed deployment - answers with no name rather than an error, because the trail itself is the
     * fact the caller is entitled to and a missing name is one column, not a lost page. Lookups are memoized
     * per read: one account doing forty things is one roster query, not forty, and a walk that
     * matched thousands of rows no longer costs thousands of lookups.
     */
    private String displayNameOf(String actor, Map<String, String> names) {
        if (actor == null || actor.isBlank()) {
            return null;
        }
        if (names.containsKey(actor)) {
            return names.get(actor);
        }
        final UUID id;
        try {
            id = UUID.fromString(actor);
        } catch (IllegalArgumentException _) {
            names.put(actor, null);
            return null;
        }
        Optional<UserAccount> account = users.findById(id);
        // Membership is not part of the question: the person who did this may have left the tenant since, and
        // their name is still the answer the trail is owed.
        String name = account.map(UserAccount::displayName).orElse(null);
        names.put(actor, name);
        return name;
    }

    private record Entry(long seq, Instant occurredAt, String action, String detail, String actor) {}

    /** One recorded fact about this account, with the doing account named where the roster still knows it. */
    public record Named(
            long seq, Instant occurredAt, String action, String detail, String actor, String actorDisplayName) {}

    /**
     * {@code complete=false} means the walk stopped before the chain's beginning - at the own-row bound or the
     * walked cap - so older events were not read, which is not the same answer as "none". {@code events} is
     * newest first and carries at most {@code maxOwnEvents} rows; {@code eventsRead} counts the chain rows the
     * walk looked at.
     */
    public record OwnTrail(List<Named> events, boolean complete, long eventsRead) {

        public OwnTrail {
            events = List.copyOf(events);
        }
    }
}
