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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.protocol.ErrorCode;
import java.time.Instant;
import java.util.Objects;

/**
 * The audit half of a file transfer, shared by the two directions.
 *
 * <p>Push and pull disagree about who knows the size and the digest, and about nothing that concerns the chain:
 * both write one event before the first byte moves and one for the outcome, both write it in the same transaction
 * as the matching ledger row, and both have to say the same thing about a refusal. That pair was two nearly
 * identical copies, and the words in the detail column are not decoration - an operator filters the trail on
 * {@code root=}, {@code path=}, {@code replace=}, {@code outcome=}, {@code code=} and {@code reason=}, and the
 * conformance suites pin the exact text. Keeping the prefix composition and the failure vocabulary here means a
 * future third direction inherits the same words instead of inventing a second spelling.
 *
 * <p>The gateway call stays outside this class on purpose: waiting on a socket while holding a database connection
 * turns a slow machine into pool exhaustion for the whole control plane. Only the bookkeeping is transactional -
 * which is also why a rolled-back bookkeeping cannot recall the bytes that already moved: the caller's outcome
 * stands, and the loss is one tick of {@link AuditGapCounter} plus a structured WARN, the evidence the chain
 * check cannot see.
 */
final class TransferRecorder {

    private static final System.Logger LOG = System.getLogger(TransferRecorder.class.getName());

    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    TransferRecorder(AuditRecorder audit, UnitOfWork unitOfWork) {
        this(audit, unitOfWork, new AuditGapCounter());
    }

    TransferRecorder(AuditRecorder audit, UnitOfWork unitOfWork, AuditGapCounter auditGaps) {
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.auditGaps = Objects.requireNonNull(auditGaps, "auditGaps");
    }

    /**
     * Writes one transfer event and the bookkeeping that has to share its transaction.
     *
     * @param prefix the structural part of the detail, ending before the outcome fragment
     * @param outcome the outcome fragment, which {@link #failureFact} builds for a failed attempt
     * @param bookkeeping the ledger write; it runs in the same unit of work as the event, so a transfer cannot be
     *     on the chain without being in the table
     */
    void record(
            TenantId tenant,
            Principal caller,
            String action,
            String transferId,
            String prefix,
            String outcome,
            Instant now,
            Runnable bookkeeping) {
        String detail = AuditDetails.checked(prefix + " " + outcome);
        try {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(tenant, caller.id(), action, AuditTargets.FILE + transferId, detail, now));
                bookkeeping.run();
                return null;
            });
        } catch (RuntimeException rolledBack) {
            // Both the event and the ledger row rolled back together; this line is the only evidence the
            // transfer's outcome left no record anywhere.
            AuditGapSupport.record(
                    auditGaps, LOG, "action=" + action + " transferId=" + transferId + " tenant=" + tenant, rolledBack);
        }
    }

    /**
     * The reason has to be in the chain, not only in the caller's exception: "the agent refused this path" and
     * "the link died halfway" are different facts about a machine, and the person reading the trail a month later
     * cannot ask the client again.
     */
    static String failureFact(RuntimeException failure) {
        String code = failure instanceof FileTransferRejectedException refused
                ? refused.code().name()
                : AgentUnreachableException.class.getSimpleName();
        return "outcome=failed code=" + code + " reason=" + failure.getMessage();
    }

    /**
     * A cancelled wake-up is not a failure: the transfer was stopped by somebody who owns it, and the row has to
     * be able to say which of the two happened. The distinction is exactly what the ledger is read for.
     */
    static State failedState(RuntimeException failure) {
        return failure instanceof FileTransferRejectedException refused && refused.code() == ErrorCode.CANCELLED
                ? State.CANCELLED
                : State.FAILED;
    }
}
