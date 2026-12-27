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
package com.lightningpom.platform.tck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.TransferLedger.Verified;
import com.lightningpom.protocol.FileDirection;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The fleet-window, retention and instruction half of the shared {@link TransferLedger} suite: what a report reads,
 * when a row stops being evidence, and how a cancel instruction lives on a row.
 *
 * <p>Extracted from {@link TransferLedgerTck} for the same reason as {@link TransferLedgerScenarios}; the states a
 * scenario asserts are passed in so the suite class keeps the {@code State} literals its inventory reads.
 */
final class TransferLedgerFleetScenarios {

    private TransferLedgerFleetScenarios() {}

    static void recentAnswersNewestFirstAndOnlyAsManyAsWereAskedFor(TransferLedger ledger, LedgerFixture fx) {
        String first = openAt(ledger, fx, fx.base(), "deploy/a.jar");
        String second = openAt(ledger, fx, fx.base().plusSeconds(10), "deploy/b.jar");
        String third = openAt(ledger, fx, fx.base().plusSeconds(20), "deploy/c.jar");

        List<Transfer> rows = ledger.recent(fx.tenant(), fx.agent(), 2);

        assertEquals(2, rows.size(), "the cap is the caller's, and a list endpoint depends on it");
        assertEquals(third, rows.getFirst().transferId());
        assertEquals(second, rows.get(1).transferId());
        assertTrue(ledger.find(fx.tenant(), first).isPresent(), "capping the answer does not drop the row");
    }

    static void recentIsScopedToOneAgent(TransferLedger ledger, LedgerFixture fx) {
        String mine = open(ledger, fx, "apps", "deploy/app.jar", 4_096);
        ledger.opened(Transfer.beginning(
                UUID.randomUUID().toString(),
                fx.tenant(),
                AgentId.random(),
                FileDirection.PULL,
                "apps",
                "logs/app.log",
                1,
                fx.sha(),
                fx.base()));

        List<Transfer> rows = ledger.recent(fx.tenant(), fx.agent(), 10);

        assertEquals(1, rows.size());
        assertEquals(mine, rows.getFirst().transferId());
    }

    static void aFleetWindowIsAnsweredPerMachineAndCappedPerMachine(TransferLedger ledger, LedgerFixture fx) {
        String first = openAt(ledger, fx, fx.base(), "deploy/first.jar");
        String second = openAt(ledger, fx, fx.base().plusSeconds(10), "deploy/second.jar");
        String third = openAt(ledger, fx, fx.base().plusSeconds(20), "deploy/third.jar");
        AgentId other = AgentId.random();
        String theirs = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                theirs, fx.tenant(), other, FileDirection.PULL, "apps", "logs/theirs.log", 1L, fx.sha(), fx.base()));

        List<TransferLedger.AgentWindow> windows =
                ledger.recentForAgents(fx.tenant(), List.of(fx.agent(), other, AgentId.random()), 2);

        assertEquals(3, windows.size(), "one window per machine named, in the order they were named");
        assertEquals(fx.agent(), windows.getFirst().agent());
        assertEquals(
                List.of(third, second),
                windows.getFirst().rows().stream()
                        .map(row -> row.transfer().transferId())
                        .toList(),
                "newest first, and the cap is this machine's own two rows while a third one exists");
        assertEquals(1, windows.get(1).rows().size(), "the other machine's own rows, not a slice of a shared cap");
        assertEquals(theirs, windows.get(1).rows().getFirst().transfer().transferId());
        assertTrue(windows.get(2).rows().isEmpty(), "a machine with no rows is an empty window, not a missing one");
        assertTrue(ledger.find(fx.tenant(), first).isPresent(), "capping the window drops no row");
    }

    static void aFleetWindowCarriesEachRowsCancelInstructionAndOnlyThisTenantsRows(
            TransferLedger ledger, LedgerFixture fx, State cancelled, State inFlight) {
        String asked = open(ledger, fx, "apps", "deploy/asked.jar", 4_096);
        String quiet = open(ledger, fx, "apps", "deploy/quiet.jar", 4_096);
        String ended = open(ledger, fx, "apps", "deploy/ended.jar", 4_096);
        assertTrue(ledger.requestCancel(fx.tenant(), asked, "stop", fx.base().plusSeconds(5)));
        assertTrue(
                ledger.requestCancel(fx.tenant(), ended, "too late", fx.base().plusSeconds(5)));
        assertTrue(ledger.finished(
                fx.tenant(), ended, cancelled, 0, null, "cancelled", fx.base().plusSeconds(6)));

        TenantId stranger = new TenantId(UUID.randomUUID());
        ledger.opened(Transfer.beginning(
                UUID.randomUUID().toString(),
                stranger,
                fx.agent(),
                FileDirection.PUSH,
                "apps",
                "theirs.jar",
                1L,
                fx.sha(),
                fx.base()));

        List<TransferLedger.AgentWindow> windows = ledger.recentForAgents(fx.tenant(), List.of(fx.agent()), 10);

        List<TransferLedger.RecentTransfer> rows = windows.getFirst().rows();
        assertEquals(3, rows.size(), "another tenant's row for the same machine is not this tenant's window");
        assertEquals(
                List.of(asked),
                rows.stream()
                        .filter(TransferLedger.RecentTransfer::cancelRequested)
                        .map(row -> row.transfer().transferId())
                        .toList(),
                "only the in-flight transfer somebody asked to stop carries the instruction");
        assertTrue(
                rows.stream()
                        .filter(row -> row.transfer().state() != inFlight)
                        .noneMatch(TransferLedger.RecentTransfer::cancelRequested),
                "a terminal row is never still being asked to stop");
        assertTrue(
                rows.stream().anyMatch(row -> row.transfer().transferId().equals(quiet)),
                "the quiet row is in the window and simply carries no instruction");
    }

    static void aFleetWindowRefusesANonPositiveCapAndAnswersAnEmptyFleet(TransferLedger ledger, LedgerFixture fx) {
        assertTrue(
                ledger.recentForAgents(fx.tenant(), List.of(), 5).isEmpty(),
                "no machines named is an empty answer, not a query for every machine");
        IllegalArgumentException zero = assertThrows(
                IllegalArgumentException.class, () -> ledger.recentForAgents(fx.tenant(), List.of(fx.agent()), 0));
        assertTrue(zero.getMessage().contains("perAgentLimit"), zero.getMessage());
        assertThrows(
                IllegalArgumentException.class, () -> ledger.recentForAgents(fx.tenant(), List.of(fx.agent()), -1));
    }

    static void collectionDropsWhatIsOldAndLeavesWhatIsNot(TransferLedger ledger, LedgerFixture fx, State completed) {
        Instant now = fx.base().plus(fx.keep()).plusSeconds(1);
        String staleFinished = open(ledger, fx, "apps", "deploy/old.jar", 1);
        ledger.finished(fx.tenant(), staleFinished, completed, 1, new Verified(1, fx.sha()), "done", fx.base());
        String staleInFlight = open(ledger, fx, "apps", "deploy/abandoned.jar", 2);
        String fresh = openAt(ledger, fx, now.minusSeconds(60), "deploy/now.jar");

        int collected = ledger.collect(now, fx.keep());

        assertEquals(2, collected, "both rows touched before the keep window go, the in-flight one included");
        assertFalse(ledger.find(fx.tenant(), staleFinished).isPresent());
        assertFalse(ledger.find(fx.tenant(), staleInFlight).isPresent());
        assertTrue(ledger.find(fx.tenant(), fresh).isPresent(), "a transfer opened just now is not garbage");
    }

    static void thePathDigestCarriesNeitherTheRootNorThePath() {
        String digest = TransferLedger.pathDigest("apps", "deploy/app.jar");

        assertFalse(digest.contains("apps"));
        assertFalse(digest.contains("app.jar"));
        assertTrue(digest.matches("[0-9a-f]{64}"), digest);
        assertEquals(
                digest,
                TransferLedger.pathDigest("apps", "deploy/app.jar"),
                "the same path has to digest the same way every time, or lookups quietly stop finding rows");
    }

    static void anInstructionLeftOnAnInFlightRowIsTheReasonTheDriverWillRead(TransferLedger ledger, LedgerFixture fx) {
        String id = open(ledger, fx, "apps", "deploy/app.jar", 4_096);

        assertFalse(
                ledger.cancelRequested(fx.tenant(), id).isPresent(),
                "an untouched transfer is not being asked to stop");
        assertTrue(ledger.requestCancel(
                fx.tenant(), id, "the operator changed their mind", fx.base().plusSeconds(30)));
        assertEquals(
                "the operator changed their mind",
                ledger.cancelRequested(fx.tenant(), id).orElseThrow(),
                "the reason has to come back as it was written: it is what the agent will be told");
    }

    static void anInstructionOnATransferThatAlreadyEndedIsRefusedAndLeavesNoClaimBehind(
            TransferLedger ledger, LedgerFixture fx, State completed, State cancelled) {
        String id = open(ledger, fx, "apps", "deploy/app.jar", 4_096);
        ledger.finished(
                fx.tenant(),
                id,
                completed,
                4_096,
                new Verified(4_096, fx.sha()),
                "done",
                fx.base().plusSeconds(5));

        assertFalse(
                ledger.requestCancel(fx.tenant(), id, "too late", fx.base().plusSeconds(10)),
                "a terminal row is a record of what happened, not something still being asked to stop");
        assertFalse(ledger.cancelRequested(fx.tenant(), id).isPresent());

        // The other direction is the one a driver races: closing must clear the instruction it acted on.
        String second = open(ledger, fx, "apps", "deploy/twice.jar", 1);
        ledger.requestCancel(fx.tenant(), second, "stop", fx.base().plusSeconds(20));
        ledger.finished(
                fx.tenant(), second, cancelled, 0, null, "cancelled", fx.base().plusSeconds(21));
        assertFalse(
                ledger.cancelRequested(fx.tenant(), second).isPresent(),
                "an instruction nobody can act on any more must not stay readable on a finished row");
    }

    static void anotherTenantCanNeitherReadNorLeaveAnInstructionOnIt(TransferLedger ledger, LedgerFixture fx) {
        String id = open(ledger, fx, "apps", "deploy/app.jar", 4_096);
        TenantId other = TenantId.parse("00000000-0000-0000-0000-000000000007");

        assertFalse(
                ledger.requestCancel(other, id, "not mine to stop", fx.base().plusSeconds(5)),
                "a transfer id is not an invitation: the row belongs to the tenant that opened it");
        assertFalse(ledger.cancelRequested(other, id).isPresent());
        assertTrue(
                ledger.cancelRequested(fx.tenant(), id).isEmpty(), "and none of that touched the owning tenant's row");
    }

    static void anInstructionKeepsTheRowAliveForTheDriverThatHasNotPolledYet(TransferLedger ledger, LedgerFixture fx) {
        String id = open(ledger, fx, "apps", "deploy/app.jar", 4_096);
        Instant justInsideTheWindow = fx.base().plus(fx.keep()).minusSeconds(60);

        assertTrue(ledger.requestCancel(fx.tenant(), id, "stop", justInsideTheWindow));
        int collected = ledger.collect(fx.base().plus(fx.keep()).plusSeconds(1), fx.keep());

        assertEquals(
                0,
                collected,
                "the row was touched by the instruction, so it is not the stale thing a collector would drop"
                        + " before the driver ever got to read it");
        assertTrue(ledger.cancelRequested(fx.tenant(), id).isPresent());
    }

    static void aProgressReportMovesTheBytesAndTheStampThatSayWhetherTheTransferIsMoving(
            TransferLedger ledger, LedgerFixture fx, State inFlight) {
        String id = open(ledger, fx, "apps", "deploy/big.jar", 16L << 20);
        Instant moved = fx.base().plusSeconds(30);

        assertTrue(ledger.progress(fx.tenant(), id, 1L << 20, moved));

        Transfer row = ledger.find(fx.tenant(), id).orElseThrow();
        assertEquals(1L << 20, row.bytesTransferred(), "the row now says how far the bytes got");
        assertEquals(inFlight, row.state(), "reporting progress is not closing anything");
        assertEquals(moved, row.progressAt());
        assertEquals(moved, row.updatedAt(), "and tending a transfer is also a touch on the row");
    }

    static void aProgressReportForATransferThatAlreadyEndedIsRefusedAndChangesNothing(
            TransferLedger ledger, LedgerFixture fx, State completed) {
        String id = open(ledger, fx, "apps", "deploy/late.jar", 4_096);
        ledger.finished(
                fx.tenant(),
                id,
                completed,
                4_096,
                new Verified(4_096, fx.sha()),
                "ok",
                fx.base().plusSeconds(10));
        Transfer before = ledger.find(fx.tenant(), id).orElseThrow();

        assertFalse(
                ledger.progress(fx.tenant(), id, 4_096, fx.base().plusSeconds(20)),
                "a late acknowledgement is not allowed to reopen a closed transfer");

        Transfer after = ledger.find(fx.tenant(), id).orElseThrow();
        assertEquals(before.state(), after.state());
        assertEquals(before.bytesTransferred(), after.bytesTransferred());
        assertEquals(before.progressAt(), after.progressAt());
    }

    static void anotherTenantCannotReportProgressOnSomebodyElsesTransfer(TransferLedger ledger, LedgerFixture fx) {
        String id = open(ledger, fx, "apps", "deploy/other.jar", 4_096);
        TenantId elsewhere = new TenantId(UUID.randomUUID());

        assertFalse(ledger.progress(elsewhere, id, 4_096, fx.base().plusSeconds(5)));
        assertEquals(
                0,
                ledger.find(fx.tenant(), id).orElseThrow().bytesTransferred(),
                "the row still reports what its own tenant's driver said");
    }

    static void anInstructionKeepsTheRowAliveWithoutMakingItLookLikeItIsMoving(
            TransferLedger ledger, LedgerFixture fx) {
        String id = open(ledger, fx, "apps", "deploy/stuck.jar", 8L << 20);
        Instant lastBlock = fx.base().plusSeconds(60);
        ledger.progress(fx.tenant(), id, 1L << 20, lastBlock);

        Instant operatorActed = fx.base().plusSeconds(3_000);
        assertTrue(ledger.requestCancel(fx.tenant(), id, "please stop", operatorActed));

        Transfer row = ledger.find(fx.tenant(), id).orElseThrow();
        assertEquals(operatorActed, row.updatedAt(), "the touch is recorded, and the collector honours it");
        assertEquals(
                lastBlock,
                row.progressAt(),
                "but nothing moved, and a page that reads the touch as movement would call this healthy");
        assertEquals(1L << 20, row.bytesTransferred(), "the bytes the driver reported stay as reported");
    }

    private static String open(
            TransferLedger ledger, LedgerFixture fx, String rootId, String relativePath, long sizeBytes) {
        return openAt(ledger, fx, rootId, relativePath, sizeBytes, fx.base());
    }

    private static String openAt(TransferLedger ledger, LedgerFixture fx, Instant at, String relativePath) {
        return openAt(ledger, fx, "apps", relativePath, 1L, at);
    }

    private static String openAt(
            TransferLedger ledger, LedgerFixture fx, String rootId, String relativePath, long sizeBytes, Instant at) {
        String id = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                id, fx.tenant(), fx.agent(), FileDirection.PUSH, rootId, relativePath, sizeBytes, fx.sha(), at));
        return id;
    }
}
