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
package com.lightningpom.core.transfer;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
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
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Closes a push the agent has published but whose driver died before it could write the terminal. The agent
 * reports the published transfer in its heartbeat; the
 * instance holding the session finds the row still {@code IN_FLIGHT} and closes it {@code COMPLETED}, so the
 * file that is already whole on the machine stops being counted as a stalled transfer. The other orphan —
 * bytes stopped halfway — is never reported completed, so it stays {@code IN_FLIGHT} and the two shapes no
 * longer look alike on the ops page.
 *
 * <p>No operator is present, so this lives outside {@code core.usecase} (whose public methods must name a
 * {@code Principal} first) and writes under a synthetic actor {@code agent:<id>}, the same shape as
 * {@code RegisterAgentUseCase}'s {@code enrollment:} and {@code BootstrapAdminAccount}'s {@code system}. It is
 * a write driven by the machine's own report — a cousin of {@code agent.register} — not a timer's self-check,
 * so it does not reopen the "reads do not enter the chain" rule.
 *
 * <p>Idempotent and bounded to the reporting machine: a row already terminal, belonging to another agent, or
 * unknown to this tenant is skipped, and the close itself re-checks {@code IN_FLIGHT} in its own write
 * condition, so a driver that finishes between the read and the write wins and no second event is recorded.
 */
public final class TransferReconciler {

    public static final String ACTION = "file.push.reconcile";

    private final TransferLedger ledger;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public TransferReconciler(TransferLedger ledger, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    /**
     * Reconciles the transfers one agent says it has published. Returns how many rows this call actually
     * closed, which is what a caller asserts against; a beat that reports already-closed transfers returns
     * zero rather than rewriting history.
     */
    public int reconcile(TenantId tenant, AgentId agent, List<String> completedTransferIds, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(now, "now");
        int reconciled = 0;
        for (String transferId : completedTransferIds) {
            Optional<Transfer> found = ledger.find(tenant, transferId);
            if (found.isEmpty()) {
                continue;
            }
            Transfer row = found.get();
            if (row.state() != State.IN_FLIGHT || !row.agent().equals(agent)) {
                continue;
            }
            // The agent verified the digest at publish, so the declared size and digest are the file's now.
            String detail =
                    AuditDetails.of("outcome", "reconciled", "sizeBytes", row.sizeBytes(), "sha256", row.sha256());
            String actor = "agent:" + agent;
            Boolean closed = unitOfWork.run(() -> {
                boolean didClose = ledger.finished(
                        tenant,
                        transferId,
                        State.COMPLETED,
                        row.sizeBytes(),
                        new Verified(row.sizeBytes(), row.sha256()),
                        detail,
                        now);
                if (didClose) {
                    audit.append(AuditEvent.of(tenant, actor, ACTION, AuditTargets.FILE + transferId, detail, now));
                }
                return didClose;
            });
            if (Boolean.TRUE.equals(closed)) {
                reconciled++;
            }
        }
        return reconciled;
    }
}
