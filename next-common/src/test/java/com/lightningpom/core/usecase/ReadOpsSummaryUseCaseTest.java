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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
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
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The platform's own numbers, checked against a state the test can describe in one line.
 *
 * <p>Each assertion names the failure it would hide. A count that silently includes another tenant, a
 * suspended owner counted as somebody who can administer the box, a window that filled up and reported a floor
 * as a total — every one of those makes the page <em>look</em> healthy while being wrong, which is the specific
 * way a monitoring surface costs more than it returns.
 */
class ReadOpsSummaryUseCaseTest {

    private static final TenantId HOME = TenantId.STANDALONE;
    private static final TenantId ELSEWHERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000ee"));
    private static final Instant NOW = Instant.parse("2026-11-03T10:00:00Z");
    private static final Duration FIFTEEN = Duration.ofMinutes(15);

    private final Principal owner = new Principal("operator", HOME, Set.of(Role.OWNER));

    /**
     * The gap counter is the only number the chain cannot produce: the event and the head rolled back
     * together, so an integrity check reports zero gaps. It accumulates until restart instead of being
     * replaced by a later, smaller reading, and the page must show it for a monitor to alert on.
     */
    @Test
    void theAuditGapCountGrowsAndIsNeverReplacedByALaterReading() {
        AuditGapCounter gaps = new AuditGapCounter();
        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(
                new Roster(), new Fleet(), new Ledger(), new ExpiredInstructionCounter(), gaps);

        assertEquals(0L, useCase.read(owner, FIFTEEN, NOW).auditGaps());
        gaps.record();
        gaps.record();
        assertEquals(2L, useCase.read(owner, FIFTEEN, NOW).auditGaps());
    }

    /** The count is a read of this instance's most recent prune, replacing rather than accumulating. */
    @Test
    void theExpiredInstructionCountIsTheLastPruneOnThisInstance() {
        ExpiredInstructionCounter counter = new ExpiredInstructionCounter();
        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(new Roster(), new Fleet(), new Ledger(), counter);

        assertEquals(0, useCase.read(owner, FIFTEEN, NOW).expiredAbortInstructions());
        counter.record(3);
        assertEquals(3, useCase.read(owner, FIFTEEN, NOW).expiredAbortInstructions());
        counter.record(1);
        Principal watcher = new Principal("watcher", HOME, Set.of(Role.OBSERVER));
        assertEquals(
                1,
                useCase.watch(watcher, FIFTEEN, ReadOpsSummaryUseCase.Limits.none(), NOW)
                        .expiredAbortInstructions());
    }

    @Test
    void theRosterNumbersAreTheOnesFromTheTenantTheCallerStandsIn() {
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        users.put(HOME, Set.of(Role.OBSERVER), UserAccount.Status.ACTIVE, true);
        users.put(HOME, Set.of(Role.OPERATOR), UserAccount.Status.DISABLED, false);
        users.put(ELSEWHERE, Set.of(Role.OWNER, Role.OPERATOR, Role.OBSERVER), UserAccount.Status.ACTIVE, true);

        OpsSummary summary = new ReadOpsSummaryUseCase(users, new Fleet(), new Ledger()).read(owner, FIFTEEN, NOW);

        assertEquals(3, summary.members(), "one member of the other tenant is not this tenant's business");
        assertEquals(1, summary.activeOwners());
        assertEquals(1, summary.cannotSignIn(), "the disabled operator is the one who cannot sign in");
        assertEquals(1, summary.owingPasswordChange(), "and the owe-a-change flag is counted here, not there");
        assertTrue(summary.complete(), "no fleet, so no window to have filled");
    }

    /**
     * The reason the field exists at all. The write-side guards refuse to let this state happen, and a page
     * that said "1 owner" here — by counting the row rather than the person who can use it — would be the tool
     * that hides the one incident this delivery spent two slices closing off.
     */
    @Test
    void aSuspendedOwnerIsNotReportedAsAnActiveOwner() {
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.DISABLED, false);
        users.put(HOME, Set.of(Role.OPERATOR), UserAccount.Status.ACTIVE, false);

        OpsSummary summary = new ReadOpsSummaryUseCase(users, new Fleet(), new Ledger()).read(owner, FIFTEEN, NOW);

        assertEquals(
                0,
                summary.activeOwners(),
                "the roles are still in the table and nobody can sign in with them — that is the tenant nobody"
                        + " can administer, and the page has to be able to say so");
        assertEquals(1, summary.cannotSignIn());
        assertEquals(2, summary.members());
    }

    @Test
    void silenceIsMeasuredAgainstTheThresholdTheCallerGives() {
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        Fleet fleet = new Fleet();
        fleet.put(HOME, "web-01", NOW.minusSeconds(30));
        fleet.put(HOME, "web-02", NOW.minus(Duration.ofMinutes(30)));

        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(users, fleet, new Ledger());

        assertEquals(1, useCase.read(owner, FIFTEEN, NOW).staleAgents(), "thirty minutes of silence is stale");
        assertEquals(
                0,
                useCase.read(owner, Duration.ofMinutes(45), NOW).staleAgents(),
                "the same machine is not stale against a longer window — the threshold is the caller's, not a"
                        + " constant buried in here");
        assertEquals(
                2,
                useCase.read(owner, FIFTEEN, NOW).agents(),
                "and staleness does not remove it from"
                        + " the fleet count: a silent machine is still a machine somebody enrolled");
    }

    @Test
    void exactlyAtTheThresholdStillCountsAsSeen() {
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        Fleet fleet = new Fleet();
        fleet.put(HOME, "web-on-time", NOW.minus(FIFTEEN));

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, new Ledger()).read(owner, FIFTEEN, NOW);

        assertEquals(
                0,
                summary.staleAgents(),
                "the boundary belongs to the clock's resolution, not to a coin flip in the comparison");
    }

    /**
     * The two buckets the front page subtracts to reach "active": a machine that has never heartbeated and a
     * machine that used to and stopped. They are disjoint, they exclude revoked rows, and {@code staleAgents}
     * keeps its older, wider meaning (every row whose last-seen is old, revoked included) for every existing
     * caller. A retired machine that never spoke is retired, not never-seen: its silence needs no attention.
     */
    @Test
    void neverSeenAndHeartbeatStaleAreDisjointAndExcludeRetiredMachines() {
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        Fleet fleet = new Fleet();
        fleet.put(HOME, "just-enrolled", NOW.minusSeconds(30));
        fleet.putSeen(HOME, "quiet", NOW.minus(Duration.ofHours(2)), NOW.minus(Duration.ofMinutes(30)));
        fleet.putSeen(HOME, "fresh", NOW.minus(Duration.ofHours(2)), NOW.minusSeconds(30));
        fleet.putRevokedSeen(
                HOME,
                "retired",
                NOW.minus(Duration.ofHours(3)),
                NOW.minus(Duration.ofHours(2)),
                NOW.minus(Duration.ofHours(1)));

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, new Ledger()).read(owner, FIFTEEN, NOW);

        assertEquals(4, summary.agents());
        assertEquals(1, summary.revokedAgents());
        assertEquals(2, summary.staleAgents(), "quiet and retired are old; the just-enrolled and fresh are not");
        assertEquals(1, summary.neverSeenAgents(), "enrollment stamped last-seen and nothing moved it");
        assertEquals(1, summary.heartbeatStaleAgents(), "quiet spoke once, then went silent; retired is excluded");
        assertEquals(
                1,
                summary.agents() - summary.revokedAgents() - summary.neverSeenAgents() - summary.heartbeatStaleAgents(),
                "the subtraction the page performs leaves exactly the fresh machine");
    }

    @Test
    void aRevokedMachineIsCountedAndStaysInTheFleet() {
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        Fleet fleet = new Fleet();
        fleet.put(HOME, "live", NOW);
        fleet.putRevoked(HOME, "gone", NOW.minus(Duration.ofHours(2)));

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, new Ledger()).read(owner, FIFTEEN, NOW);

        assertEquals(2, summary.agents());
        assertEquals(1, summary.revokedAgents());
        assertEquals(1, summary.staleAgents(), "revoked machines go silent for a reason, and the page says both");
    }

    @Test
    void onlyRowsStillInFlightAreCounted() {
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-01", NOW);
        Ledger ledger = new Ledger();
        ledger.put(inFlight(agent, "slow", NOW.minus(Duration.ofMinutes(40))));
        ledger.put(inFlight(agent, "busy", NOW.minusSeconds(5)));
        ledger.put(ended(agent, "done", TransferLedger.State.COMPLETED, NOW.minus(Duration.ofHours(1))));
        ledger.put(ended(agent, "broken", TransferLedger.State.FAILED, NOW.minus(Duration.ofHours(1))));
        ledger.cancelRequested.add("busy");

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, ledger).read(owner, FIFTEEN, NOW);

        assertEquals(2, summary.inFlightTransfers(), "a completed and a failed row are history, not movement");
        assertEquals(
                1,
                summary.stalledInFlightTransfers(),
                "one of the two has not had bytes move inside the caller's window");
        assertEquals(
                1,
                summary.cancelRequestedTransfers(),
                "somebody has asked one of them to stop and the driver has not reported back yet");
        assertTrue(summary.complete());
    }

    /**
     * The exact shape two real JVMs were measured producing on 2026-11-04: an operator filed a cancel on a
     * transfer whose bytes stopped moving forty minutes ago, and the filing itself touched the row. A page
     * that reads "last touched" reports that row as healthy at the moment somebody has begun to care about it;
     * this page reads when bytes last moved, so the row is still counted.
     */
    @Test
    void aCancelledRowWhoseBytesHaveNotMovedIsStillReportedAsStalled() {
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-orphan", NOW);
        Ledger ledger = new Ledger();
        ledger.put(touchedButNotMoved(agent, "abandoned", NOW.minus(Duration.ofMinutes(40)), NOW.minusSeconds(3)));
        ledger.cancelRequested.add("abandoned");

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, ledger).read(owner, FIFTEEN, NOW);

        assertEquals(1, summary.inFlightTransfers());
        assertEquals(1, summary.cancelRequestedTransfers(), "the instruction is on the row");
        assertEquals(
                1,
                summary.stalledInFlightTransfers(),
                "and the three-second-old touch is not allowed to become evidence that it is moving");
    }

    /**
     * The two flags are not alternatives: a cancel that has not landed describes a row that is still in flight.
     * Reporting them as one number, or letting a cancel subtract from the in-flight count, would make the page
     * say "one transfer is moving" when the honest sentence is "one is moving and one is waiting to be stopped".
     */
    @Test
    void aCancelPendingRowIsCountedInBothNumbers() {
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-02", NOW);
        Ledger ledger = new Ledger();
        ledger.put(inFlight(agent, "cancelling", NOW.minusSeconds(5)));
        ledger.cancelRequested.add("cancelling");
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, ledger).read(owner, FIFTEEN, NOW);

        assertEquals(1, summary.inFlightTransfers());
        assertEquals(1, summary.cancelRequestedTransfers());
    }

    @Test
    void aFilledWindowMakesTheTransferCountsFloorsAndSaysSo() {
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-03", NOW);
        Ledger ledger = new Ledger();
        for (int i = 0; i < ReadOpsSummaryUseCase.LEDGER_WINDOW; i++) {
            ledger.put(inFlight(agent, "row-" + i, NOW.minusSeconds(i)));
        }
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);

        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(users, fleet, ledger);

        assertFalse(
                useCase.read(owner, FIFTEEN, NOW).complete(),
                "the window filled, so the port cannot tell whether row " + ReadOpsSummaryUseCase.LEDGER_WINDOW
                        + " exists");
        ledger.rows.remove(0);
        assertTrue(
                useCase.read(owner, FIFTEEN, NOW).complete(),
                "one row under the cap is a total, and the boundary is where the claim changes");
    }

    @Test
    void anObserverCannotAskForTheSummaryBecauseItReportsWhoIsInTheTenant() {
        Principal observer = new Principal("watcher", HOME, Set.of(Role.OBSERVER));

        AuthorizationException refused = assertThrows(
                AuthorizationException.class,
                () -> new ReadOpsSummaryUseCase(new Roster(), new Fleet(), new Ledger()).read(observer, FIFTEEN, NOW));

        assertTrue(
                refused.getMessage().contains(Action.READ_MEMBERSHIP.name()),
                "a composite read is granted by the strictest fact it carries, and the message says which: "
                        + refused.getMessage());
    }

    @Test
    void aThresholdThatIsNotPositiveIsRefusedRatherThanReadAsEverythingBeingStale() {
        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(new Roster(), new Fleet(), new Ledger());

        assertThrows(IllegalArgumentException.class, () -> useCase.read(owner, Duration.ZERO, NOW));
        assertThrows(IllegalArgumentException.class, () -> useCase.read(owner, Duration.ofMinutes(-1), NOW));
    }

    /**
     * The distinction the whole verdict shape rests on: an empty {@code flags} from a read that was never asked
     * to judge is not a green light, and a page that returns the same empty list for both makes "nobody looked"
     * indistinguishable from "looked, nothing wrong". A stale row exists in both halves of this test.
     */
    @Test
    void notAskingForAVerdictIsNotTheSameAnswerAsAskingAndGettingAClearOne() {
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-10", NOW);
        Ledger ledger = new Ledger();
        ledger.put(inFlight(agent, "quiet", NOW.minusSeconds(3600)));
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);

        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(users, fleet, ledger);

        OpsSummary unasked = useCase.read(owner, FIFTEEN, NOW);
        assertEquals(1, unasked.stalledInFlightTransfers(), "the row is stalled either way; only the verdict is new");
        assertFalse(unasked.judged());
        assertTrue(unasked.flags().isEmpty());

        OpsSummary asked = useCase.read(owner, FIFTEEN, new ReadOpsSummaryUseCase.Limits(0, null), NOW);
        assertTrue(asked.judged(), "this is the half that says somebody actually asked");
        assertEquals(
                List.of("stalledInFlightTransfers=1>0"),
                asked.flags(),
                "a monitor parses these tokens, so the field, the actual and the ceiling are pinned");
    }

    @Test
    void aCeilingThatHoldsIsAJudgedReadWithNothingToReport() {
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-11", NOW);
        Ledger ledger = new Ledger();
        ledger.put(inFlight(agent, "quiet", NOW.minusSeconds(3600)));
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, ledger)
                .read(owner, FIFTEEN, new ReadOpsSummaryUseCase.Limits(5, null), NOW);

        assertTrue(summary.judged());
        assertTrue(summary.flags().isEmpty(), "one stalled row against a ceiling of five is the clear answer");

        OpsSummary exactlyAtTheCeiling = new ReadOpsSummaryUseCase(users, fleet, ledger)
                .read(owner, FIFTEEN, new ReadOpsSummaryUseCase.Limits(1, null), NOW);
        assertTrue(
                exactlyAtTheCeiling.flags().isEmpty(),
                "the ceiling is the most the caller will accept, so meeting it is not breaking it — read the "
                        + "comparison the other way and every tenant that set a limit is red on its own limit");
    }

    /**
     * Judging a ceiling nobody passed would be the platform deciding for the tenant, in the one direction the
     * monitoring note refuses: "I did not ask about cancels" must not come back as a cancel verdict.
     */
    @Test
    void onlyTheCeilingsThatWereActuallyAskedAboutAreJudged() {
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-12", NOW);
        Ledger ledger = new Ledger();
        TransferLedger.Transfer cancelling = inFlight(agent, "cancelling", NOW.minusSeconds(5));
        ledger.put(cancelling);
        ledger.cancelRequested.add("cancelling");
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, ledger)
                .read(owner, FIFTEEN, new ReadOpsSummaryUseCase.Limits(99, null), NOW);

        assertEquals(1, summary.cancelRequestedTransfers(), "the count is still reported, unasked and unjudged");
        assertTrue(
                summary.flags().isEmpty(),
                "stalled was judged and cleared; cancelRequested was not asked about and must not answer");
    }

    /**
     * A filled window makes the numbers floors. That is not the tenant being unhealthy — it is this verdict
     * being made out of incomplete counts — so it rides along only when a verdict was asked for, and it is the
     * only thing in the list when nothing exceeded.
     */
    @Test
    void aVerdictMadeOutOfFloorsSaysSoWithoutCallingTheTenantUnhealthy() {
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-13", NOW);
        Ledger ledger = new Ledger();
        for (int i = 0; i < ReadOpsSummaryUseCase.LEDGER_WINDOW; i++) {
            ledger.put(inFlight(agent, "row-" + i, NOW.minusSeconds(i)));
        }
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);

        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(users, fleet, ledger);

        assertEquals(
                List.of("countsAreFloors=true"),
                useCase.read(owner, FIFTEEN, new ReadOpsSummaryUseCase.Limits(0, null), NOW)
                        .flags(),
                "every row moved within the window, so nothing is exceeded — the only honest flag is the count's own");
        assertTrue(
                useCase.read(owner, FIFTEEN, NOW).flags().isEmpty(),
                "no verdict asked for, no floor flag either: complete=false already says it");
    }

    @Test
    void aNegativeCeilingIsRefusedRatherThanGuessedAt() {
        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(new Roster(), new Fleet(), new Ledger());

        assertThrows(IllegalArgumentException.class, () -> new ReadOpsSummaryUseCase.Limits(-1, null));
        assertThrows(IllegalArgumentException.class, () -> new ReadOpsSummaryUseCase.Limits(null, -1));
        assertFalse(
                new ReadOpsSummaryUseCase.Limits(null, null).judged(),
                "both halves absent is the unasked read, and zero on either is a real ceiling");
        assertTrue(new ReadOpsSummaryUseCase.Limits(0, 0).judged());
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.read(owner, FIFTEEN, new ReadOpsSummaryUseCase.Limits(-1, null), NOW));
    }

    /**
     * The reason a second read exists: a monitoring process must be able to ask whether bytes stopped moving
     * without being told who administers the tenant. The observer role already holds the fleet and transfer
     * reads, so the smaller page needs no new permission — and the bigger page stays closed to it, which is
     * the half that must not silently become one page.
     */
    @Test
    void aMonitorAsksTheMachineQuestionsWithoutBeingToldWhoAdministersTheTenant() {
        Principal watcher = new Principal("monitor", HOME, Set.of(Role.OBSERVER));
        Fleet fleet = new Fleet();
        AgentId agent = fleet.put(HOME, "web-20", NOW.minusSeconds(3600));
        Ledger ledger = new Ledger();
        ledger.put(inFlight(agent, "quiet", NOW.minusSeconds(3600)));
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(users, fleet, ledger);

        ReadOpsSummaryUseCase.OpsWatch watch =
                useCase.watch(watcher, FIFTEEN, ReadOpsSummaryUseCase.Limits.none(), NOW);
        assertEquals(1, watch.agents());
        assertEquals(1, watch.staleAgents());
        assertEquals(1, watch.stalledInFlightTransfers());

        AuthorizationException refused =
                assertThrows(AuthorizationException.class, () -> useCase.read(watcher, FIFTEEN, NOW));
        assertTrue(
                refused.getMessage().contains(Action.READ_MEMBERSHIP.name()),
                "the roster half is still gated by the roster's own action: " + refused.getMessage());
    }

    /**
     * Two reads must not be two definitions of the same count. Every field the smaller page shares with the
     * bigger one is asserted equal here, from one fixture holding a revoked machine, a stale machine and both
     * a stalled and a cancelled row — swap any pair of them in the shared method and this goes red.
     */
    @Test
    void theTwoReadsCountOneFleetFromTheSameNumbers() {
        Fleet fleet = new Fleet();
        AgentId live = fleet.put(HOME, "web-21", NOW.minusSeconds(7200));
        AgentId retired = fleet.putRevoked(HOME, "web-22", NOW.minusSeconds(7200));
        Ledger ledger = new Ledger();
        ledger.put(inFlight(live, "moving-quietly", NOW.minusSeconds(3600)));
        ledger.put(inFlight(retired, "cancelling", NOW.minusSeconds(5)));
        ledger.cancelRequested.add("cancelling");
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);
        ReadOpsSummaryUseCase useCase = new ReadOpsSummaryUseCase(users, fleet, ledger);
        ReadOpsSummaryUseCase.Limits ceilings = new ReadOpsSummaryUseCase.Limits(0, 0);

        OpsSummary page = useCase.read(owner, FIFTEEN, ceilings, NOW);
        ReadOpsSummaryUseCase.OpsWatch watch = useCase.watch(owner, FIFTEEN, ceilings, NOW);

        assertEquals(page.agents(), watch.agents());
        assertEquals(page.revokedAgents(), watch.revokedAgents());
        assertEquals(page.staleAgents(), watch.staleAgents());
        assertEquals(page.inFlightTransfers(), watch.inFlightTransfers());
        assertEquals(page.cancelRequestedTransfers(), watch.cancelRequestedTransfers());
        assertEquals(page.stalledInFlightTransfers(), watch.stalledInFlightTransfers());
        assertEquals(page.complete(), watch.complete());
        assertEquals(page.judged(), watch.judged());
        assertEquals(page.flags(), watch.flags());
        assertEquals(List.of("stalledInFlightTransfers=1>0", "cancelRequestedTransfers=1>0"), watch.flags());
    }

    @Test
    void theWatchScopesToTheTenantTheCallerStandsIn() {
        Fleet fleet = new Fleet();
        AgentId home = fleet.put(HOME, "web-23", NOW.minusSeconds(7200));
        AgentId elsewhere = fleet.put(ELSEWHERE, "web-24", NOW.minusSeconds(7200));
        Ledger ledger = new Ledger();
        // the tenants named explicitly, because inFlight(...) files its rows in HOME: a row filed in the wrong
        // tenant would make this test prove the opposite of what it is for
        ledger.put(new TransferLedger.Transfer(
                "home-row",
                HOME,
                home,
                FileDirection.PUSH,
                "digest-home",
                1024,
                "sha",
                TransferLedger.State.IN_FLIGHT,
                512,
                "",
                NOW.minusSeconds(7260),
                NOW.minusSeconds(7200),
                NOW.minusSeconds(7200)));
        ledger.put(new TransferLedger.Transfer(
                "other-row",
                ELSEWHERE,
                elsewhere,
                FileDirection.PUSH,
                "digest-other",
                1024,
                "sha",
                TransferLedger.State.IN_FLIGHT,
                512,
                "",
                NOW.minusSeconds(7260),
                NOW.minusSeconds(7200),
                NOW.minusSeconds(7200)));
        Principal visitor = new Principal("in-the-other-place", ELSEWHERE, Set.of(Role.OPERATOR));

        ReadOpsSummaryUseCase.OpsWatch watch = new ReadOpsSummaryUseCase(new Roster(), fleet, ledger)
                .watch(visitor, FIFTEEN, ReadOpsSummaryUseCase.Limits.none(), NOW);

        assertEquals(1, watch.agents(), "the fleet of the tenant the session stands in, not the fleet of the box");
        assertEquals(1, watch.inFlightTransfers());
        assertEquals(1, watch.stalledInFlightTransfers());
    }

    @Test
    void aStaleMachineThatWasRetiredIsNotReportedAsASecretOfTheSmallPage() {
        Fleet fleet = new Fleet();
        fleet.putRevoked(HOME, "web-25", NOW.minusSeconds(7200));
        Principal watcher = new Principal("monitor", HOME, Set.of(Role.OBSERVER));

        ReadOpsSummaryUseCase.OpsWatch watch = new ReadOpsSummaryUseCase(new Roster(), fleet, new Ledger())
                .watch(watcher, FIFTEEN, ReadOpsSummaryUseCase.Limits.none(), NOW);

        assertEquals(1, watch.revokedAgents());
        assertEquals(
                1,
                watch.staleAgents(),
                "the floor §6.1 measured: a retired machine is stale forever, so this pair must travel together "
                        + "and a ratio built on staleAgents has to subtract revokedAgents itself");
    }

    /**
     * The page asks the ledger for the whole fleet once, not once per machine. The fake's single-agent reads
     * throw, so a return to the old loop reddens every test here; this one pins the shape that replaced it,
     * and both machines' rows are asserted to be in the one answer.
     */
    @Test
    void theFleetIsReadInOneWindowRatherThanOneQueryPerMachine() {
        Fleet fleet = new Fleet();
        AgentId first = fleet.put(HOME, "web-30", NOW);
        AgentId second = fleet.put(HOME, "web-31", NOW);
        Ledger ledger = new Ledger();
        ledger.put(inFlight(first, "one", NOW.minusSeconds(5)));
        ledger.put(inFlight(second, "two", NOW.minusSeconds(5)));
        Roster users = new Roster();
        users.put(HOME, Set.of(Role.OWNER), UserAccount.Status.ACTIVE, false);

        OpsSummary summary = new ReadOpsSummaryUseCase(users, fleet, ledger).read(owner, FIFTEEN, NOW);

        assertEquals(1, ledger.fleetReads, "two machines, one fleet read");
        assertEquals(2, summary.inFlightTransfers(), "and both machines' rows are in that one answer");
        assertEquals(0, summary.stalledInFlightTransfers(), "both rows moved inside the caller's window");
    }

    private static TransferLedger.Transfer inFlight(AgentId agent, String id, Instant lastMoved) {
        return new TransferLedger.Transfer(
                id,
                HOME,
                agent,
                FileDirection.PUSH,
                "digest-" + id,
                1024,
                "sha",
                TransferLedger.State.IN_FLIGHT,
                512,
                "",
                lastMoved.minusSeconds(60),
                lastMoved,
                lastMoved);
    }

    /**
     * The shape the two-JVM measurement left behind: somebody filed a cancel, which touches the row, and the
     * bytes have not moved since. A page that reads the touch as movement reports this as healthy.
     */
    private static TransferLedger.Transfer touchedButNotMoved(
            AgentId agent, String id, Instant lastMoved, Instant touched) {
        return new TransferLedger.Transfer(
                id,
                HOME,
                agent,
                FileDirection.PUSH,
                "digest-" + id,
                1024,
                "sha",
                TransferLedger.State.IN_FLIGHT,
                512,
                "",
                lastMoved.minusSeconds(60),
                touched,
                lastMoved);
    }

    private static TransferLedger.Transfer ended(
            AgentId agent, String id, TransferLedger.State state, Instant lastMoved) {
        return new TransferLedger.Transfer(
                id,
                HOME,
                agent,
                FileDirection.PUSH,
                "digest-" + id,
                1024,
                "sha",
                state,
                1024,
                "",
                lastMoved.minusSeconds(60),
                lastMoved,
                lastMoved);
    }

    /**
     * A roster that stores what the page reads: roles, status, and whether the account still owes a change.
     * Everything else the port can do is refused out loud, because a fake that quietly accepts a write would
     * let a future test here believe it had set up state it did not.
     */
    private static final class Roster implements UserStore {

        private final List<Map.Entry<TenantId, UserStore.TenantMember>> members = new ArrayList<>();

        void put(TenantId tenant, Set<Role> roles, UserAccount.Status status, boolean owingRotation) {
            UUID id = UUID.randomUUID();
            members.add(Map.entry(
                    tenant, new UserStore.TenantMember(id, "u-" + id, "U", roles, status, owingRotation, false)));
        }

        @Override
        public List<UserStore.TenantMember> membersIn(TenantId tenant) {
            return members.stream()
                    .filter(entry -> entry.getKey().equals(tenant))
                    .map(Map.Entry::getValue)
                    .toList();
        }

        @Override
        public void save(UserAccount account, TenantId homeTenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public Optional<UserAccount> findByLogin(String loginName) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public Set<Role> rolesOf(UUID userId, TenantId tenant) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public void addMembership(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public int removeRolesUnlessLastOwner(UUID userId, TenantId tenant, Set<Role> roles, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public List<UserStore.Membership> membershipsOf(UUID userId) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public void updatePassword(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public void updatePasswordRequiringRotation(UUID userId, String passwordHash, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public int suspendUnlessLastActiveOwner(UUID userId, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public void reinstate(UUID userId, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public boolean hasAnyUser() {
            throw new UnsupportedOperationException("this page reads");
        }
    }

    private static final class Fleet implements AgentStore {

        private final List<AgentRecord> records = new ArrayList<>();

        AgentId put(TenantId tenant, String name, Instant lastSeenAt) {
            return put(tenant, name, lastSeenAt, lastSeenAt, null);
        }

        AgentId putRevoked(TenantId tenant, String name, Instant lastSeenAt) {
            return put(tenant, name, lastSeenAt, lastSeenAt, lastSeenAt.plusSeconds(1));
        }

        AgentId putSeen(TenantId tenant, String name, Instant enrolledAt, Instant lastSeenAt) {
            return put(tenant, name, enrolledAt, lastSeenAt, null);
        }

        AgentId putRevokedSeen(
                TenantId tenant, String name, Instant enrolledAt, Instant lastSeenAt, Instant revokedAt) {
            return put(tenant, name, enrolledAt, lastSeenAt, revokedAt);
        }

        private AgentId put(TenantId tenant, String name, Instant enrolledAt, Instant lastSeenAt, Instant revokedAt) {
            AgentId id = AgentId.random();
            records.add(new AgentRecord(id, tenant, name, "key-" + name, "1.0.0", enrolledAt, lastSeenAt, revokedAt));
            return id;
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return records.stream()
                    .filter(record -> record.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void save(AgentRecord agent) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            throw new UnsupportedOperationException("this page reads");
        }
    }

    private static final class Ledger implements TransferLedger {

        private final List<Transfer> rows = new ArrayList<>();
        private final Set<String> cancelRequested = new HashSet<>();
        private int fleetReads;

        void put(Transfer transfer) {
            rows.add(transfer);
        }

        /**
         * The page no longer reads one machine at a time: when it did, this fake's per-machine methods were the
         * N+1. They throw now, so a regression reddens every test in this class rather than passing on a fake
         * that is happy to be asked a query per machine.
         */
        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            throw new UnsupportedOperationException("the page reads the fleet window, not one machine at a time");
        }

        @Override
        public List<TransferLedger.AgentWindow> recentForAgents(
                TenantId tenant, List<AgentId> agents, int perAgentLimit) {
            fleetReads++;
            List<TransferLedger.AgentWindow> windows = new ArrayList<>();
            for (AgentId agent : agents) {
                List<TransferLedger.RecentTransfer> window = new ArrayList<>();
                for (Transfer row : rows) {
                    if (!row.tenant().equals(tenant) || !row.agent().equals(agent)) {
                        continue;
                    }
                    window.add(new TransferLedger.RecentTransfer(row, cancelRequested.contains(row.transferId())));
                }
                windows.add(new TransferLedger.AgentWindow(
                        agent, window.size() <= perAgentLimit ? window : window.subList(0, perAgentLimit)));
            }
            return List.copyOf(windows);
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            throw new UnsupportedOperationException("the cancel instruction travels with the fleet window");
        }

        @Override
        public void opened(Transfer transfer) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public boolean finished(
                TenantId tenant,
                String transferId,
                State state,
                long bytesTransferred,
                Verified verified,
                String detail,
                Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public Optional<Transfer> find(TenantId tenant, String transferId) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public Optional<Transfer> findById(String transferId) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            throw new UnsupportedOperationException("this page reads");
        }

        @Override
        public int collect(Instant now, Duration keep) {
            throw new UnsupportedOperationException("this page reads");
        }
    }
}
