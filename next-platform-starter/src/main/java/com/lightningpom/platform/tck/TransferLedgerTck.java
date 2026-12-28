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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Conformance suite every {@link TransferLedger} implementation has to pass, memory and database alike.
 *
 * <p>The point is that the two deliveries answer the same questions the same way: what is in flight, how did
 * it end, and when does a row stop being evidence. An operator who switches delivery, or who reads a row
 * written by another instance, should not be looking at a different set of rules about what
 * {@code IN_FLIGHT} means.
 *
 * <p>The scenarios live in {@link TransferLedgerScenarios} and {@link TransferLedgerFleetScenarios}; each
 * {@code @Test} here names the states it exercises because the ledger-state inventory reads this class's
 * bytecode for the vocabulary coverage.
 */
public abstract class TransferLedgerTck {

    protected static final Instant BASE = Instant.parse("2026-11-02T00:00:00Z");
    protected static final Duration KEEP = Duration.ofHours(4);

    protected static final TenantId TENANT = TenantId.STANDALONE;
    protected static final AgentId AGENT = AgentId.random();
    protected static final String SHA = "a".repeat(64);

    @Test
    void oneTransferIdBelongsToTheTenantThatOpenedIt() {
        TransferLedgerScenarios.oneTransferIdBelongsToTheTenantThatOpenedIt(freshLedger(), fixture());
    }

    @Test
    void anOverLongRowTextIsStoredWithinTheColumnWidthOnEveryAdapter() {
        TransferLedgerScenarios.anOverLongRowTextIsStoredWithinTheColumnWidthOnEveryAdapter(
                freshLedger(), fixture(), State.FAILED);
    }

    /**
     * A ledger with no history in it.
     */
    protected abstract TransferLedger freshLedger();

    @Test
    void aTransferNobodyOpenedIsNotThere() {
        TransferLedgerScenarios.aTransferNobodyOpenedIsNotThere(freshLedger(), fixture());
    }

    @Test
    void anOpenedTransferCarriesTheNumbersItWasDeclaredWith() {
        TransferLedger ledger = freshLedger();
        TransferLedgerScenarios.anOpenedTransferCarriesTheNumbersItWasDeclaredWith(
                ledger, fixture(), open(ledger, "apps", "deploy/app.jar", 4_096), State.IN_FLIGHT);
    }

    @Test
    void aTerminalRewritesTheRowItBelongsTo() {
        TransferLedger ledger = freshLedger();
        TransferLedgerScenarios.aTerminalRewritesTheRowItBelongsTo(
                ledger, fixture(), open(ledger, "apps", "deploy/app.jar", 4_096), State.COMPLETED);
    }

    @Test
    void aPullClosesWithTheNumbersTheReceiverMeasuredAndAQuietCloseErasesNothing() {
        TransferLedgerScenarios.aPullClosesWithTheNumbersTheReceiverMeasuredAndAQuietCloseErasesNothing(
                freshLedger(), fixture(), State.COMPLETED, State.FAILED);
    }

    @Test
    void aTerminalForATransferNobodyOpenedChangesNothing() {
        TransferLedgerScenarios.aTerminalForATransferNobodyOpenedChangesNothing(freshLedger(), fixture(), State.FAILED);
    }

    @Test
    void aRowIsReadableByItsIdAloneAndTheReadCarriesItsTenant() {
        TransferLedger ledger = freshLedger();
        TransferLedgerScenarios.aRowIsReadableByItsIdAloneAndTheReadCarriesItsTenant(
                ledger, fixture(), open(ledger, "apps", "deploy/app.jar", 4_096));
    }

    @Test
    void aSecondCloseChangesNothingAndTheFirstOneWins() {
        TransferLedger ledger = freshLedger();
        TransferLedgerScenarios.aSecondCloseChangesNothingAndTheFirstOneWins(
                ledger, fixture(), open(ledger, "apps", "deploy/app.jar", 4_096), State.COMPLETED, State.FAILED);
    }

    @Test
    void concurrentClosesHaveExactlyOneWinner() throws InterruptedException {
        TransferLedgerScenarios.concurrentClosesHaveExactlyOneWinner(freshLedger(), fixture(), State.COMPLETED);
    }

    @Test
    void aSecondOpenOfTheSameIdIsAResumeNotAnotherTransfer() {
        TransferLedger ledger = freshLedger();
        TransferLedgerScenarios.aSecondOpenOfTheSameIdIsAResumeNotAnotherTransfer(
                ledger, fixture(), open(ledger, "apps", "deploy/app.jar", 4_096), State.IN_FLIGHT);
    }

    @Test
    void anotherTenantCannotReadItOrCloseIt() {
        TransferLedger ledger = freshLedger();
        TransferLedgerScenarios.anotherTenantCannotReadItOrCloseIt(
                ledger, fixture(), open(ledger, "apps", "deploy/app.jar", 4_096), State.CANCELLED, State.IN_FLIGHT);
    }

    @Test
    void recentAnswersNewestFirstAndOnlyAsManyAsWereAskedFor() {
        TransferLedgerFleetScenarios.recentAnswersNewestFirstAndOnlyAsManyAsWereAskedFor(freshLedger(), fixture());
    }

    @Test
    void recentIsScopedToOneAgent() {
        TransferLedgerFleetScenarios.recentIsScopedToOneAgent(freshLedger(), fixture());
    }

    @Test
    void aFleetWindowIsAnsweredPerMachineAndCappedPerMachine() {
        TransferLedgerFleetScenarios.aFleetWindowIsAnsweredPerMachineAndCappedPerMachine(freshLedger(), fixture());
    }

    @Test
    void aFleetWindowCarriesEachRowsCancelInstructionAndOnlyThisTenantsRows() {
        TransferLedgerFleetScenarios.aFleetWindowCarriesEachRowsCancelInstructionAndOnlyThisTenantsRows(
                freshLedger(), fixture(), State.CANCELLED, State.IN_FLIGHT);
    }

    @Test
    void aFleetWindowRefusesANonPositiveCapAndAnswersAnEmptyFleet() {
        TransferLedgerFleetScenarios.aFleetWindowRefusesANonPositiveCapAndAnswersAnEmptyFleet(freshLedger(), fixture());
    }

    @Test
    void collectionDropsWhatIsOldAndLeavesWhatIsNot() {
        TransferLedgerFleetScenarios.collectionDropsWhatIsOldAndLeavesWhatIsNot(
                freshLedger(), fixture(), State.COMPLETED);
    }

    @Test
    void thePathDigestCarriesNeitherTheRootNorThePath() {
        TransferLedgerFleetScenarios.thePathDigestCarriesNeitherTheRootNorThePath();
    }

    @Test
    void anInstructionLeftOnAnInFlightRowIsTheReasonTheDriverWillRead() {
        TransferLedgerFleetScenarios.anInstructionLeftOnAnInFlightRowIsTheReasonTheDriverWillRead(
                freshLedger(), fixture());
    }

    @Test
    void anInstructionOnATransferThatAlreadyEndedIsRefusedAndLeavesNoClaimBehind() {
        TransferLedgerFleetScenarios.anInstructionOnATransferThatAlreadyEndedIsRefusedAndLeavesNoClaimBehind(
                freshLedger(), fixture(), State.COMPLETED, State.CANCELLED);
    }

    @Test
    void anotherTenantCanNeitherReadNorLeaveAnInstructionOnIt() {
        TransferLedgerFleetScenarios.anotherTenantCanNeitherReadNorLeaveAnInstructionOnIt(freshLedger(), fixture());
    }

    @Test
    void anInstructionKeepsTheRowAliveForTheDriverThatHasNotPolledYet() {
        TransferLedgerFleetScenarios.anInstructionKeepsTheRowAliveForTheDriverThatHasNotPolledYet(
                freshLedger(), fixture());
    }

    @Test
    void aProgressReportMovesTheBytesAndTheStampThatSayWhetherTheTransferIsMoving() {
        TransferLedgerFleetScenarios.aProgressReportMovesTheBytesAndTheStampThatSayWhetherTheTransferIsMoving(
                freshLedger(), fixture(), State.IN_FLIGHT);
    }

    @Test
    void aProgressReportForATransferThatAlreadyEndedIsRefusedAndChangesNothing() {
        TransferLedgerFleetScenarios.aProgressReportForATransferThatAlreadyEndedIsRefusedAndChangesNothing(
                freshLedger(), fixture(), State.COMPLETED);
    }

    @Test
    void anotherTenantCannotReportProgressOnSomebodyElsesTransfer() {
        TransferLedgerFleetScenarios.anotherTenantCannotReportProgressOnSomebodyElsesTransfer(freshLedger(), fixture());
    }

    @Test
    void anInstructionKeepsTheRowAliveWithoutMakingItLookLikeItIsMoving() {
        TransferLedgerFleetScenarios.anInstructionKeepsTheRowAliveWithoutMakingItLookLikeItIsMoving(
                freshLedger(), fixture());
    }

    private static LedgerFixture fixture() {
        return new LedgerFixture(BASE, KEEP, TENANT, AGENT, SHA);
    }

    protected String open(TransferLedger ledger, String rootId, String relativePath, long sizeBytes) {
        return openAt(ledger, rootId, relativePath, sizeBytes, BASE);
    }

    private String openAt(TransferLedger ledger, String rootId, String relativePath, long sizeBytes, Instant at) {
        String id = UUID.randomUUID().toString();
        ledger.opened(
                Transfer.beginning(id, TENANT, AGENT, FileDirection.PUSH, rootId, relativePath, sizeBytes, SHA, at));
        return id;
    }
}
