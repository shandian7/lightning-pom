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
package com.lightningpom.asset.core.transfer;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.TransferLedger.Verified;
import com.lightningpom.core.port.UnitOfWork;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Closes a pull whose driver died, using the one fact that outlives the driver: this instance's spool
 * and its published files.
 *
 * <p>No operator is present, so this lives outside {@code core.usecase} and writes under the synthetic actor
 * {@code spool} — the same family as {@code agent:<id>}, {@code enrollment:} and {@code system}. It is a
 * write driven by the platform's own disk, not a timer's self-check, so it does not reopen "reads do not
 * enter the chain".
 *
 * <p>Two answers, because the spool distinguishes them: a <em>published</em> download is a complete file
 * whose digest verified, so its row closes {@code COMPLETED} with the numbers the receiver measured; a
 * <em>half-received</em> transfer whose own deadline passed never became a file, so the row closes
 * {@code FAILED} keeping the bytes it had reported. Both are idempotent: the ledger's close refuses a
 * terminal row, so a driver that wins the race is not overwritten and no second event is recorded.
 */
public final class PullSpoolReconciler {

    public static final String ACTION = "file.pull.reconcile";

    /**
     * The actor a spool-driven write carries. Not {@code system}: this is this instance's disk talking, and
     * a reader of the chain should be able to tell that the terminal was not written by the driver.
     */
    public static final String ACTOR = "spool";

    private final TransferLedger ledger;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public PullSpoolReconciler(TransferLedger ledger, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    /**
     * Closes every leftover whose row is still in flight. Returns how many rows this call actually closed,
     * which is what a caller asserts against; a leftover whose row already ended returns nothing to do.
     */
    public int reconcile(SpoolLeftovers leftovers, Instant now) {
        Objects.requireNonNull(leftovers, "leftovers");
        Objects.requireNonNull(now, "now");
        int closed = 0;
        for (SpoolLeftovers.Delivered delivered : leftovers.delivered()) {
            closed += closeDelivered(delivered, now);
        }
        for (String abandoned : leftovers.abandoned()) {
            closed += closeAbandoned(abandoned, now);
        }
        return closed;
    }

    /**
     * Closes one published download. A leftover that cannot be closed must not stop the others: its row stays
     * IN_FLIGHT and the next pull retries it, while the remaining leftovers are still evidence nobody else
     * will close. Returns how many rows (0 or 1) this leftover contributed.
     */
    private int closeDelivered(SpoolLeftovers.Delivered delivered, Instant now) {
        Optional<Transfer> found = ledger.findById(delivered.transferId());
        if (found.isEmpty() || found.get().state() != State.IN_FLIGHT) {
            return 0;
        }
        String detail = AuditDetails.of(
                "outcome", "reconciled", "sizeBytes", delivered.sizeBytes(), "sha256", delivered.sha256());
        try {
            return close(
                            found.get(),
                            State.COMPLETED,
                            delivered.sizeBytes(),
                            new Verified(delivered.sizeBytes(), delivered.sha256()),
                            detail,
                            now)
                    ? 1
                    : 0;
        } catch (RuntimeException cannotClose) {
            // swallow: the unit of work rolled the ledger write back with the audit append; nothing changed.
            logBestEffortFailure(cannotClose);
            return 0;
        }
    }

    /** Closes one half-received transfer whose own deadline passed; same best-effort rule as the published half. */
    private int closeAbandoned(String abandoned, Instant now) {
        Optional<Transfer> found = ledger.findById(abandoned);
        if (found.isEmpty() || found.get().state() != State.IN_FLIGHT) {
            return 0;
        }
        String detail = AuditDetails.of(
                "outcome",
                "failed",
                "reason",
                "the receiving instance never finished the file; its own deadline passed");
        try {
            return close(found.get(), State.FAILED, found.get().bytesTransferred(), null, detail, now) ? 1 : 0;
        } catch (RuntimeException cannotClose) {
            // swallow: same rule as the published half: the failure is confined to this leftover.
            logBestEffortFailure(cannotClose);
            return 0;
        }
    }

    private static void logBestEffortFailure(RuntimeException failure) {
        System.getLogger(PullSpoolReconciler.class.getName())
                .log(System.Logger.Level.WARNING, "best-effort operation failed", failure);
    }

    private boolean close(
            Transfer row, State terminal, long bytesTransferred, Verified verified, String detail, Instant now) {
        Boolean closed = unitOfWork.run(() -> {
            boolean didClose =
                    ledger.finished(row.tenant(), row.transferId(), terminal, bytesTransferred, verified, detail, now);
            if (didClose) {
                audit.append(
                        AuditEvent.of(row.tenant(), ACTOR, ACTION, AuditTargets.FILE + row.transferId(), detail, now));
            }
            return didClose;
        });
        return Boolean.TRUE.equals(closed);
    }
}
