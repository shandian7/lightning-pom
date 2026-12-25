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
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Who this tenant used to contain, so that taking somebody's last role is not the end of the story.
 *
 * <p>Revocation is total: remove a person's last role and they leave the roster, which is the only
 * place an owner can read a user id from. Granting a role back has always worked — {@code GrantMembershipUseCase}
 * asks only that the account exists, not that it is already a member — so what the delivery was missing was not
 * the write but the <em>id</em>. This was called "legal but not a way to work": the record of every
 * removal is already in this tenant's chain, and an operator could go read it. This turns that read into an
 * endpoint.
 *
 * <p><b>Why the source is the tenant's own chain and not the account table.</b> The alternative is a lookup by
 * login name across all accounts, and the delivery has refused that shape at every door: {@code membersIn}
 * answers only for the tenant you stand in, {@code membershipsOf} is shown to nobody but its owner, and a
 * failed login gives one fixed sentence for three different causes. A search that names people this tenant does
 * not contain would answer, for every id and name on the box, "is that somebody?" — from a route any tenant's
 * owner can call. The chain has no such problem: it can only ever name people <em>this tenant</em> removed with
 * its own hands, and the caller is already entitled to read every row of it.
 *
 * <p>Two consequences of that choice worth stating, because both are limits a reader would otherwise fill in
 * wrongly. <b>Only removals are visible, not absences.</b> A person who was never in this tenant cannot be found
 * here, and was never this tenant's to add. <b>Only what the trail shows.</b> The walk is capped like
 * {@link VerifyAuditChainUseCase}'s, and {@link FormerReading#complete()} says whether it stopped early — an
 * older removal deeper in a very long chain is not invented by a short list.
 *
 * <p><b>Someone who came back is not a former member.</b> A grant after a revoke clears the row from this list,
 * because the roster already shows them and this list exists to answer a question the roster cannot. Deduping
 * the other way — one row per removal — would show a person who left, returned, and left again as several
 * people, which is how an operator ends up granting twice.
 *
 * <p><b>Names come from the account row, not from the event.</b> The revoke event records an id
 * ({@code user/<uuid>}) because that is what a membership row is keyed by; the login name is read live so the
 * list cannot show a name the account no longer has. An id whose row is missing is still listed with its id:
 * accounts are never deleted today, and if that ever changes, a removal this tenant performed silently
 * disappearing from the list of removals it performed would be the wrong failure.
 *
 * <p>Newest removal first, then by login name for people removed in the same instant: an operator scanning for
 * "who did we just lose" reads the top of the list, and a roster-shaped list that happens to be in an order no
 * one chose is how the wrong row gets clicked.
 */
public final class ListFormerTenantMembersUseCase {

    /** The prefix {@code RevokeMembershipUseCase} writes into the chain; the two are read as one contract. */
    private static final String USER_TARGET_PREFIX = AuditTargets.USER;

    private final UserStore users;
    private final AuditRecorder audit;
    private final int pageSize;
    private final long maxEvents;

    public ListFormerTenantMembersUseCase(UserStore users, AuditRecorder audit, int pageSize, long maxEvents) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        this.users = Objects.requireNonNull(users, "users");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.pageSize = pageSize;
        this.maxEvents = maxEvents;
    }

    public FormerReading list(Principal caller) {
        TenantId tenant = caller.tenant();
        // The same permission that reads the roster reads this: "who is here" and "who was here" are one
        // question about one tenant, and splitting them would let a deployment grant the list of people
        // someone used to have while withholding the people they have.
        RoleBasedAuthorizer.require(caller, Action.READ_MEMBERSHIP, tenant);

        Map<UUID, Removal> latest = new LinkedHashMap<>();
        AuditChainWalk.Walk walk = AuditChainWalk.forward(audit, tenant, pageSize, maxEvents, page -> {
            for (AuditChainEntry entry : page) {
                Removal removal = removalOf(entry.event(), entry.seq());
                if (removal != null) {
                    // Overwrite rather than keep-first: a later removal of the same person is the one still in
                    // effect, and the walk moves forward through the chain.
                    latest.put(removal.userId(), removal);
                }
            }
            return false;
        });
        boolean complete = walk.complete();
        long events = walk.eventsRead();

        List<UUID> removedIds = List.copyOf(latest.keySet());
        // Two questions about the same people, each asked once for the whole page: what the account is called
        // now, and whether it came back. Asking them per row is how a list of former members becomes one query
        // per person - the names come from the account rows, and membership is read per tenant exactly as
        // before, so a person who returned here is absent from this list while a role in another tenant
        // changes nothing.
        Map<UUID, UserAccount> accounts = users.findByIds(removedIds);
        Set<UUID> stillMembers = users.membersAmong(tenant, removedIds);
        List<FormerMember> members = latest.values().stream()
                .filter(removal -> !stillMembers.contains(removal.userId()))
                .map(removal -> {
                    UserAccount existing = accounts.get(removal.userId());
                    return existing == null
                            ? new FormerMember(removal.userId(), null, null, removal.seq(), removal.occurredAt())
                            : new FormerMember(
                                    removal.userId(),
                                    existing.loginName(),
                                    existing.displayName(),
                                    removal.seq(),
                                    removal.occurredAt());
                })
                .sorted(Comparator.comparingLong(FormerMember::removedAtSeq)
                        .reversed()
                        .thenComparing(member ->
                                member.loginName() == null ? member.userId().toString() : member.loginName()))
                .toList();
        return new FormerReading(members, complete, events);
    }

    /**
     * Parsed rather than searched for in the detail text: the target is the field a membership removal is keyed
     * by, so a change to the wording of a refusal cannot silently make a person unfindable here.
     */
    private static Removal removalOf(AuditEvent event, long seq) {
        if (!RevokeMembershipUseCase.ACTION.equals(event.action())) {
            return null;
        }
        String target = event.target();
        if (target == null || !target.startsWith(USER_TARGET_PREFIX)) {
            return null;
        }
        try {
            return new Removal(UUID.fromString(target.substring(USER_TARGET_PREFIX.length())), seq, event.occurredAt());
        } catch (IllegalArgumentException _) {
            // Events are written by this delivery, so a target that is not an id is either a future shape this
            // code has not been told about or a tampered row. Neither is a person to offer to re-add; skipping
            // keeps one odd event from failing the whole read for an operator who wants the other eleven.
            return null;
        }
    }

    private record Removal(UUID userId, long seq, Instant occurredAt) {}

    /**
     * One person this tenant removed and has not brought back. {@code loginName} is null only when the account
     * row is gone; the id is always there, because that is what the grant route needs.
     */
    public record FormerMember(
            UUID userId, String loginName, String displayName, long removedAtSeq, Instant removedAt) {}

    /**
     * {@code complete=false} means the walk stopped at the cap: the list is what the trail showed within
     * {@code events} rows, not a claim that nobody else was ever removed. Same honesty rule as
     * {@code /audit/health}, which says so instead of quietly reporting a partial walk as a verified chain.
     */
    public record FormerReading(List<FormerMember> members, boolean complete, long eventsRead) {

        public FormerReading {
            members = List.copyOf(members);
        }
    }
}
