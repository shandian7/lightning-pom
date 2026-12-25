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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.protocol.ErrorCode;
import java.time.Instant;
import java.util.UUID;

/**
 * Gives up on a transfer, on both sides, and records that somebody decided to.
 *
 * <p>This is the operation the ledger exists for. A cancel has to answer three questions before it touches
 * anybody: does the caller's tenant own this transfer, does that agent own it, and is it still running. The
 * audit chain can answer the first two only by being read end to end, and the chain is not a lookup index —
 * so the row the previous slices added is what makes this endpoint possible without turning it into a scan.
 *
 * <p>An id that is not in this tenant's ledger is refused as {@code NOT_FOUND}, not as "not yours": the
 * difference would tell a caller probing ids that somebody else has one. Same reasoning as the transfers list.
 *
 * <p>Two records come out of one cancel, written by two threads, and that split is deliberate. This use case
 * appends {@code file.transfer.cancel} — the instruction, with who gave it. The thread that was driving the
 * transfer wakes up, fails, and writes the transfer's own terminal event with {@code code=CANCELLED} and
 * closes the ledger row. Recording only the instruction would leave the transfer looking unfinished; recording
 * only the terminal would lose who asked.
 *
 * <p>The instruction is written to the <em>row</em> as well as the chain, which is what lets a cancel land on
 * any instance in a cluster. The one that answers the request is usually not the one holding the agent's
 * socket, so it records the decision, tries the fast path locally, and says 202 either way — "recorded", not
 * "stopped". The instance that is driving the transfer reads the row while it waits for acknowledgements and
 * is the one that tells the customer's machine. What is promised is therefore exactly what any single instance
 * can do: the decision is durable and attributable, and it reaches the party that can act on it.
 */
public final class CancelTransferUseCase {

    public static final String ACTION = "file.transfer.cancel";

    private final AgentStore agents;
    private final TransferLedger ledger;
    private final FileTransferControl control;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CancelTransferUseCase(
            AgentStore agents,
            TransferLedger ledger,
            FileTransferControl control,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.agents = agents;
        this.ledger = ledger;
        this.control = control;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public Transfer cancel(
            Principal caller, TenantId tenant, AgentId agent, String transferId, String reason, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.CANCEL_TRANSFER, tenant);
        try {
            RoleBasedAuthorizer.requireRow(
                    caller, Action.CANCEL_TRANSFER, ResourceType.TRANSFER, tenant, UUID.fromString(transferId), null);
        } catch (IllegalArgumentException notAUuid) {
            throw new RowScopeDeniedException("transfer " + transferId + " is outside this caller's data scope");
        }

        Transfer row = ledger.find(tenant, transferId)
                .orElseThrow(() -> new FileTransferRejectedException(
                        ErrorCode.NOT_FOUND, "no transfer " + transferId + " is known to this tenant"));
        if (!row.agent().equals(agent)) {
            throw new FileTransferRejectedException(
                    ErrorCode.NOT_FOUND, "no transfer " + transferId + " is known for that agent");
        }
        if (row.state() != State.IN_FLIGHT) {
            throw new FileTransferRejectedException(
                    ErrorCode.CONFLICT, "that transfer already ended as " + row.state());
        }

        // Revoked means "no longer managed", and a cancel is an instruction to the machine. The ledger row
        // can still say IN_FLIGHT for a machine that was revoked mid-transfer — the session was cut, and
        // whoever was driving it has already been woken — so the row cannot be the only authority here.
        // The lookup and both refusals live in AgentScope, the same pair every command and transfer entry
        // uses, so this route cannot drift from what "the machine is gone" means elsewhere.
        AgentRecord machine = AgentScope.requireActive(agents, tenant, agent);

        String instruction = reason == null || reason.isBlank() ? "no reason given" : reason.trim();
        String detail = AuditDetails.of(
                "agent",
                agent,
                "state",
                row.state(),
                "actor",
                caller.id(),
                "reason",
                reason == null || reason.isBlank() ? "not given" : reason);
        unitOfWork.run(() -> {
            audit.append(
                    AuditEvent.of(tenant, caller.id(), ACTION, AuditTargets.FILE + transferId, truncate(detail), now));
            // The instruction goes in the same transaction as the event: between the three questions above and
            // this write the transfer may have ended, and a
            // recorded decision nobody can act on is a claim the chain cannot support. Throwing here rolls
            // the event back with it, and the sequence number with both.
            if (!ledger.requestCancel(tenant, transferId, truncate(instruction), now)) {
                throw new FileTransferRejectedException(
                        ErrorCode.CONFLICT, "that transfer ended before the instruction could be recorded");
            }
            return null;
        });

        // The driver may be a different process. Whether it is or not, the instruction above is what it reads;
        // this call is only the fast path for the transfer this instance happens to be driving.
        control.cancel(machine, transferId, instruction);
        return row;
    }

    private static String truncate(String detail) {
        return detail.length() <= AuditEvent.MAX_DETAIL_CHARS
                ? detail
                : detail.substring(0, AuditEvent.MAX_DETAIL_CHARS);
    }
}
