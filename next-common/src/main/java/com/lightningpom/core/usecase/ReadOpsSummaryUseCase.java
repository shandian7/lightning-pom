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
package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Asks the platform how its own tenant looks right now: who can sign in, which machines are talking, what is
 * moving. Every number on this page already exists in the database, so it adds no new fact, only a place to
 * stand and look at several at once.
 *
 * <p><b>It is authorized by {@code READ_MEMBERSHIP}, which is the strictest thing it reports.</b> No new
 * action was invented: a composite read that carries roster facts must not be easier to call than the roster
 * itself, and an extra permission would be a second way to answer the same question, granted independently of
 * the first.
 *
 * <p><b>The counts are reports, and one of them is a canary.</b> {@code activeOwners} is the same number the
 * last-owner guards refuse to let reach zero, and it is deliberately not a gate: the guard lives in the write's
 * own {@code WHERE}, and a count in a read path would be the disproven read-then-decide shape wearing a
 * different hat. What it is good for is whether a hand has been in the database: a non-zero {@code agents} with
 * {@code activeOwners == 0} is a tenant nobody can administer from inside it.
 *
 * <p><b>Silence has two names, and the old one is unchanged.</b> {@code staleAgents} still means "last seen
 * before the caller's window", revoked machines included, because a retired row keeps its last-seen date by
 * design. The front page also needs to separate the two reasons a live machine is not active: a machine whose
 * {@code lastSeenAt} never moved past {@code enrolledAt} has never heartbeated, and one that did speak but
 * fell silent is heartbeat-stale. Both new buckets exclude revoked machines, so subtracting the three known
 * buckets from {@code agents} leaves the active count without a fourth definition of "active".
 *
 * <p><b>The transfer numbers come from windows, so {@code complete} says when they are floors.</b> The ledger
 * answers "the recent transfers of one agent", not "every in-flight transfer in a tenant", so a fleet read is
 * one bounded window per machine. If any window filled up, the counts stop being totals and the flag flips —
 * the vocabulary {@code AuditReading.possiblyMore} already uses for a page it could not see past. An operator
 * needs the difference between "two transfers are moving" and "at least two, and I stopped counting".
 *
 * <p>{@code stalledInFlightTransfers} makes the crash case visible without pretending to fix it: a transfer
 * whose session died between {@code opened} and {@code finished} keeps its {@code IN_FLIGHT} state. Two
 * boundaries are the delivery's own. The ledger's {@code collect} eventually drops rows it has not seen move in
 * a while, so this counts <em>registered</em> stalls, not every transfer that ever stopped answering. And the
 * age measured is {@code Transfer.progressAt} — when the driver last said bytes arrived — not
 * {@code updatedAt}, which moves whenever anybody touches the row, including an operator filing a cancel;
 * reading the latter made an abandoned row report itself fresh at the moment somebody acted on it.
 *
 * <p><b>The verdicts arrived later than the counts, on purpose.</b> A caller may hand this read ceilings and
 * get back the list they broke; the page already holds every number a verdict needs, so it adds no scheduler,
 * no outbound client and no second history. The ceiling comes from the caller — {@link Limits#none()} means
 * "counts and no judgement", which is not the same answer as judged-and-clear, and that is why {@code judged}
 * travels next to {@code flags}. Two candidate predicates were rejected: {@code activeOwners} is not judgeable
 * because the write's own {@code WHERE} makes zero unreachable here, and {@code staleAgents} is not judgeable
 * yet because revoked machines stay "last seen" forever by design, so any ratio on it would fire for ever.
 * <p><b>Two reads, one computation.</b> {@link #watch} answers the same machine questions with the roster half
 * taken out: a monitoring process is not a person, and giving it the roster counts is a privacy call, not this
 * class's. It is authorized by {@code READ_AGENTS}, the strictest fact the smaller read carries, so no new
 * permission is invented and nothing a role could already see is widened. Both reads call the same
 * {@code fleet(...)}, so a stalled row is defined once.
 *
 * <p>Reading this writes nothing into the audit chain: the chain records changes and the people who made them.
 */
public final class ReadOpsSummaryUseCase {

    /** How long a machine may be silent before the page calls it stale, when the caller does not say. */
    public static final Duration DEFAULT_STALE_AFTER = Duration.ofMinutes(15);

    /**
     * Rows pulled per agent. Sized so that a machine which has genuinely moved more than this many files since
     * its last window read is rare enough that the operator reading {@code complete=false} will go look at the
     * per-agent list rather than trust the total.
     */
    static final int LEDGER_WINDOW = 200;

    private final UserStore users;
    private final AgentStore agents;
    private final TransferLedger ledger;
    private final ExpiredInstructionCounter expiredInstructions;
    private final AuditGapCounter auditGaps;

    /** The three-store shape the unit suites were built against; it carries a fresh, empty counter. */
    public ReadOpsSummaryUseCase(UserStore users, AgentStore agents, TransferLedger ledger) {
        this(users, agents, ledger, new ExpiredInstructionCounter(), new AuditGapCounter());
    }

    public ReadOpsSummaryUseCase(
            UserStore users, AgentStore agents, TransferLedger ledger, ExpiredInstructionCounter expiredInstructions) {
        this(users, agents, ledger, expiredInstructions, new AuditGapCounter());
    }

    /** The production shape: one instance-wide gap counter shared with the dispatch use case. */
    public ReadOpsSummaryUseCase(
            UserStore users,
            AgentStore agents,
            TransferLedger ledger,
            ExpiredInstructionCounter expiredInstructions,
            AuditGapCounter auditGaps) {
        this.users = Objects.requireNonNull(users, "users");
        this.agents = Objects.requireNonNull(agents, "agents");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.expiredInstructions = Objects.requireNonNull(expiredInstructions, "expiredInstructions");
        this.auditGaps = Objects.requireNonNull(auditGaps, "auditGaps");
    }

    /**
     * The operator page: the roster facts first, then the same fleet computation the monitor read uses. A
     * non-positive {@code staleAfter} is caller error, refused rather than silently defaulted.
     */
    public OpsSummary read(Principal caller, Duration staleAfter, Instant now) {
        return read(caller, staleAfter, Limits.none(), now);
    }

    public OpsSummary read(Principal caller, Duration staleAfter, Limits limits, Instant now) {
        TenantId tenant = caller.tenant();
        ResolvedScope memberScope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_MEMBERSHIP, ResourceType.MEMBERSHIP, tenant);

        if (staleAfter == null || staleAfter.isZero() || staleAfter.isNegative()) {
            throw new IllegalArgumentException("staleAfter must be a positive duration, got " + staleAfter);
        }
        Objects.requireNonNull(limits, "limits");

        int members = 0;
        int activeOwners = 0;
        int cannotSignIn = 0;
        int owingRotation = 0;
        for (UserStore.TenantMember member : users.membersIn(tenant)) {
            if (!memberScope.allows(member.userId(), member.userId().toString(), caller.id())) {
                continue;
            }
            members++;
            boolean active = member.status() == UserAccount.Status.ACTIVE;
            if (!active) {
                cannotSignIn++;
            } else if (member.roles().contains(Role.OWNER)) {
                activeOwners++;
            }
            if (member.passwordChangeRequired()) {
                owingRotation++;
            }
        }

        Fleet fleet = fleet(tenant, staleAfter, now, agentScope());

        return new OpsSummary(
                members,
                activeOwners,
                cannotSignIn,
                owingRotation,
                fleet.count(),
                fleet.revoked(),
                fleet.stale(),
                fleet.neverSeen(),
                fleet.heartbeatStale(),
                fleet.inFlight(),
                fleet.cancelRequested(),
                fleet.stalled(),
                expiredInstructions.lastPass(),
                auditGaps.count(),
                fleet.complete(),
                limits.judged(),
                verdict(limits, fleet.complete(), fleet.stalled(), fleet.cancelRequested()));
    }

    /**
     * The fleet and transfer half, and the only place those counts are computed: the monitor read below
     * answers from the same method, so a stalled row counts as one number rather than two implementations.
     */
    private Fleet fleet(TenantId tenant, Duration staleAfter, Instant now, ResolvedScope agentScope) {
        List<AgentRecord> agents = this.agents.list(tenant).stream()
                .filter(agent -> agentScope.allows(agent.id().value(), null, null))
                .toList();
        Instant staleBefore = now.minus(staleAfter);
        int revoked = 0;
        int stale = 0;
        int neverSeen = 0;
        int heartbeatStale = 0;
        // Revoked machines are counted rather than skipped: the page reports what is there, and a retired
        // agent that keeps a last-seen date is the documented shape of that field. The two new buckets are
        // disjoint from revoked by construction: a machine that was retired before it ever spoke is retired,
        // not never-seen; its silence is already explained by the revocation.
        for (AgentRecord agent : agents) {
            if (agent.isRevoked()) {
                revoked++;
            }
            if (agent.lastSeenAt().isBefore(staleBefore)) {
                stale++;
            }
            if (!agent.isRevoked()) {
                if (agent.lastSeenAt().equals(agent.enrolledAt())) {
                    // Enrollment stamps both fields with the same instant; a machine whose last-seen never
                    // moved past it has never heartbeated at all.
                    neverSeen++;
                } else if (agent.lastSeenAt().isBefore(staleBefore)) {
                    heartbeatStale++;
                }
            }
        }

        int inFlight = 0;
        int cancelRequested = 0;
        int stalled = 0;
        boolean complete = true;
        List<TransferLedger.AgentWindow> windows = ledger.recentForAgents(
                tenant, agents.stream().map(AgentRecord::id).toList(), LEDGER_WINDOW);
        for (TransferLedger.AgentWindow window : windows) {
            if (window.rows().size() >= LEDGER_WINDOW) {
                complete = false;
            }
            for (TransferLedger.RecentTransfer recent : window.rows()) {
                TransferLedger.Transfer transfer = recent.transfer();
                if (transfer.state() != TransferLedger.State.IN_FLIGHT) {
                    continue;
                }
                inFlight++;
                if (recent.cancelRequested()) {
                    cancelRequested++;
                }
                // progressAt, not updatedAt: a cancel touches the row, and an abandoned transfer is still stalled.
                if (transfer.progressAt().isBefore(staleBefore)) {
                    stalled++;
                }
            }
        }
        return new Fleet(
                agents.size(), revoked, stale, neverSeen, heartbeatStale, inFlight, cancelRequested, stalled, complete);
    }

    /**
     * The machine half, with no roster facts in it — which is the whole point of it existing. A monitoring
     * process is not a person and must not need the roster to ask whether bytes stopped moving, and the
     * alternative (granting it the roster) is a privacy decision this read deliberately does not make.
     * Authorized by {@code READ_AGENTS}, the strictest fact it carries, and that is already a read an
     * observer role holds: no new action, and no widening of what any existing role can see.
     */
    public OpsWatch watch(Principal caller, Duration staleAfter, Limits limits, Instant now) {
        TenantId tenant = caller.tenant();
        ResolvedScope agentScope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_AGENTS, ResourceType.AGENT, tenant);

        if (staleAfter == null || staleAfter.isZero() || staleAfter.isNegative()) {
            throw new IllegalArgumentException("staleAfter must be a positive duration, got " + staleAfter);
        }
        Objects.requireNonNull(limits, "limits");

        Fleet fleet = fleet(tenant, staleAfter, now, agentScope);
        return new OpsWatch(
                fleet.count(),
                fleet.revoked(),
                fleet.stale(),
                fleet.inFlight(),
                fleet.cancelRequested(),
                fleet.stalled(),
                expiredInstructions.lastPass(),
                auditGaps.count(),
                fleet.complete(),
                limits.judged(),
                verdict(limits, fleet.complete(), fleet.stalled(), fleet.cancelRequested()));
    }

    /** The counts one fleet read produces; shared by the page an operator reads and the one a monitor reads. */
    private record Fleet(
            int count,
            int revoked,
            int stale,
            int neverSeen,
            int heartbeatStale,
            int inFlight,
            int cancelRequested,
            int stalled,
            boolean complete) {}

    /**
     * What a monitor is allowed to ask without being told who is in the tenant. Deliberately the same field
     * names and the same verdict shape as {@link OpsSummary}, so a dashboard does not learn two vocabularies
     * for one fleet; the roster half simply is not here. The id-less fields also mean the record cannot be
     * mistaken for a membership projection: what it does not carry, no later reader can add by accident, and
     * the authorization on {@link #watch} decides who may read it.
     */
    private static ResolvedScope agentScope() {
        PermissionContext.Context context = PermissionContext.currentContext();
        if (context.state() == PermissionContext.ContextState.LEGACY_PERMITTED) {
            // The named background permit keeps its whole-tenant read; a missing or unusable context
            // narrows to nothing instead of widening.
            return ResolvedScope.all();
        }
        if (context.state() != PermissionContext.ContextState.BOUND) {
            throw new AuthorizationException("no usable permission context for the ops watch");
        }
        return context.snapshot().scopeOf(ResourceType.AGENT);
    }

    public record OpsWatch(
            int agents,
            int revokedAgents,
            int staleAgents,
            int inFlightTransfers,
            int cancelRequestedTransfers,
            int stalledInFlightTransfers,
            int expiredAbortInstructions,
            long auditGaps,
            boolean complete,
            boolean judged,
            List<String> flags) {}

    /**
     * Only the ceilings that were actually asked about are judged; a ceiling nobody passed is not a zero, and
     * reading it as one would make the page report green for the counts it was never asked to judge.
     */
    private static List<String> verdict(Limits limits, boolean complete, int stalled, int cancelRequested) {
        if (!limits.judged()) {
            return List.of();
        }
        List<String> flags = new ArrayList<>();
        if (limits.stalledMax() != null && stalled > limits.stalledMax()) {
            flags.add("stalledInFlightTransfers=" + stalled + ">" + limits.stalledMax());
        }
        if (limits.cancelRequestedMax() != null && cancelRequested > limits.cancelRequestedMax()) {
            flags.add("cancelRequestedTransfers=" + cancelRequested + ">" + limits.cancelRequestedMax());
        }
        if (!complete) {
            // A filled window is not a sick tenant — it is this verdict being made out of floors, so it rides
            // along only when somebody asked for a verdict at all.
            flags.add("countsAreFloors=true");
        }
        return List.copyOf(flags);
    }

    /**
     * A ceiling to judge the counts against, in the caller's units. Both halves are nullable on purpose: the
     * platform does not know how many stalled rows one tenant's operator considers a problem, and picking a
     * default here would be the same quiet choice this project refuses to make about how long "stopped" is.
     * Zero is a meaningful ceiling ("any row at all"), which is why negative numbers are refused rather than
     * read as "never red" or "always red". A ceiling nobody supplied is not judged at all, so an unasked
     * question never comes back green.
     */
    public record Limits(Integer stalledMax, Integer cancelRequestedMax) {

        /** The counts, with no judgement asked for. */
        public static Limits none() {
            return new Limits(null, null);
        }

        public Limits {
            if (stalledMax != null && stalledMax < 0) {
                throw new IllegalArgumentException("stalledMax must be zero or more, got " + stalledMax);
            }
            if (cancelRequestedMax != null && cancelRequestedMax < 0) {
                throw new IllegalArgumentException(
                        "cancelRequestedMax must be zero or more, got " + cancelRequestedMax);
            }
        }

        boolean judged() {
            return stalledMax != null || cancelRequestedMax != null;
        }
    }

    /**
     * Every count is scoped to the tenant the caller stands in, never to "the platform": this is a report an
     * operator reads about the box they are administering, not a global inventory the delivery has refused to
     * build at every other route.
     *
     * <p>{@code auditGaps} is the one number here the chain could never produce: command rows this instance
     * failed to append after the command already ran on the machine. The event and the chain head rolled back
     * together, so sequence numbers stayed contiguous and every integrity check still reports zero gaps. It is
     * instance-local and cumulative since startup; a cluster needs every instance's number, and a restart resets
     * it. The WARN emitted at the loss is the operator's only per-event evidence.
     *
     * <p>Every number is a count at the instant the caller passed in {@code now}; the page stores nothing.
     */
}
