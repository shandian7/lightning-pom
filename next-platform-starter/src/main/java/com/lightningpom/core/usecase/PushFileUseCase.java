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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FilePushGateway.FilePush;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.TransferLedger.Verified;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Puts one file on one managed machine and records that it happened.
 *
 * <p>The gateway call is deliberately outside the unit of work. Waiting on a socket while holding a
 * database connection turns a slow machine into pool exhaustion for the whole control plane; only the
 * bookkeeping afterwards is transactional. If that bookkeeping fails the command has still really run, so
 * the outcome is returned and the audit gap has to be caught by the chain check, not hidden by rolling the
 * result back.
 *
 * <p>Two events, always: one before the first byte moves and one for the outcome. The pair is what makes the
 * chain readable as a record — a start with no end is a transfer somebody has to explain, and a single
 * event written after the fact would be missing exactly the transfers that died.
 *
 * <p>Each event is written in the same transaction as the matching ledger row, which is the only order in
 * which "what is in flight" and "who asked for it" cannot disagree. A transfer on the chain but not in the
 * table would be invisible to the operator who later needs to stop it.
 */
public final class PushFileUseCase {

    public static final String START_ACTION = "file.push.start";
    public static final String FINISH_ACTION = "file.push.finish";

    private final AgentStore agents;
    private final FilePushGateway transfers;
    private final TransferRecorder recorder;
    private final TransferLedger ledger;
    /**
     * How long a row may go untouched before starting a transfer retires it — the same window
     * the transfer itself was given, so the deployment has one knob, not two.
     */
    private final Duration keep;
    /** Owned here so the audit-gap rule reads this class the way it reads the other gateway-backed use cases. */
    public PushFileUseCase(
            AgentStore agents,
            FilePushGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            Duration keep) {
        this(agents, transfers, audit, ledger, unitOfWork, keep, new AuditGapCounter());
    }

    public PushFileUseCase(
            AgentStore agents,
            FilePushGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            Duration keep,
            AuditGapCounter auditGaps) {
        this.agents = agents;
        this.transfers = transfers;
        this.recorder = new TransferRecorder(audit, unitOfWork, auditGaps);
        this.ledger = ledger;
        this.keep = Objects.requireNonNull(keep, "keep");
    }

    public Pushed push(Principal caller, TenantId tenant, AgentId id, FilePush push, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.PUSH_FILE, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.PUSH_FILE, ResourceType.AGENT, tenant, id.value(), null);

        AgentRecord agent = AgentScope.requireActive(agents, tenant, id);

        return drive(tenant, caller, agent, push, now, "outcome=started");
    }

    /**
     * Carries on with a transfer the tenant already owns, under the id that transfer already has.
     *
     * <p>This is the production entry point for resume, and the guard is the reason it could be written at all:
     * a caller-supplied transfer id is only safe once the ledger can say whose transfer it is, which is what
     * {@code TransferLedger} was built for. Until then the id had to stay server-generated, and an interrupted
     * push could only be finished by whoever held the id in-process.
     *
     * <p>What is refused: an id this tenant does not have ({@code NOT_FOUND}, the same answer as "nobody has
     * that transfer" so the endpoint cannot be used to probe other tenants' ids), an id that is still in flight
     * (two drivers on one partial is not a resume, it is a race), and — the sharpest one — an id whose row
     * declares a different file than the bytes now being offered. A transfer id names one file: if
     * size, digest or target path may change under it, "resume" becomes a way to write an arbitrary path using
     * somebody else's half-received partial as the excuse.
     *
     * <p>What is deliberately not promised: the bytes the caller is re-sending. The leg that costs something and
     * breaks is the control plane to the machine, and that leg still carries only the holes the agent reports.
     */
    public Pushed resume(Principal caller, TenantId tenant, AgentId id, FilePush push, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.PUSH_FILE, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.PUSH_FILE, ResourceType.AGENT, tenant, id.value(), null);

        AgentRecord agent = AgentScope.requireActive(agents, tenant, id);

        Transfer resumable = ledger.find(tenant, push.transferId())
                .orElseThrow(() -> new FileTransferRejectedException(
                        ErrorCode.NOT_FOUND, "no transfer " + push.transferId() + " is known to this tenant"));
        if (!resumable.agent().equals(id)) {
            throw new FileTransferRejectedException(
                    ErrorCode.NOT_FOUND, "no transfer " + push.transferId() + " is known for that agent");
        }
        // Direction is part of what the id names. A pull transfer on the same agent, size, digest and path
        // would otherwise be accepted here and driven as a push, which is a write the ledger never recorded.
        if (resumable.direction() != FileDirection.PUSH) {
            throw new FileTransferRejectedException(
                    ErrorCode.CONFLICT, "that transfer is a pull; resuming it here means continuing a push");
        }
        if (resumable.state() == State.IN_FLIGHT) {
            throw new FileTransferRejectedException(
                    ErrorCode.CONFLICT,
                    "that transfer is still running" + " (bytes so far: " + resumable.bytesTransferred()
                            + "); cancel it before resuming");
        }
        if (resumable.sizeBytes() != push.sizeBytes()
                || !resumable.sha256().equalsIgnoreCase(push.sha256().toHex())) {
            throw new FileTransferRejectedException(
                    ErrorCode.CONFLICT,
                    "that transfer was opened for " + resumable.sizeBytes()
                            + " bytes with a different digest; resume means the same file");
        }
        if (!resumable.pathDigest().equals(TransferLedger.pathDigest(push.rootId(), push.relativePath()))) {
            throw new FileTransferRejectedException(
                    ErrorCode.CONFLICT, "that transfer was opened for a different target path");
        }

        return drive(tenant, caller, agent, push, now, "outcome=started resumed=" + push.transferId());
    }

    private Pushed drive(
            TenantId tenant, Principal caller, AgentRecord agent, FilePush push, Instant now, String opening) {
        String started = opening + " sizeBytes=" + push.sizeBytes() + " sha256="
                + push.sha256().toHex();
        recorder.record(tenant, caller, START_ACTION, push.transferId(), detailPrefix(push), started, now, () -> {
            // The table's own hygiene, on the one moment that is guaranteed to arrive: somebody starting a
            // transfer. The ledger's javadoc and this delivery's docs have long said that a row older than the
            // window is no longer evidence — but nothing ever called `collect`, so an abandoned `IN_FLIGHT` row
            // sat in the table forever, keeping its phantom stall count and growing the list an operator reads.
            // No timer: this is the same reasoning that applies to the upload spool, and the cost of being
            // late is bounded by the same window the transfer itself already agreed to.
            //
            // It runs before the new row is written, in the same unit of work, so the retirement and the
            // claim about a new transfer either both stand or neither does. And it is safe to run here only
            // because a transfer that is genuinely moving keeps its own age fresh, so the rows this
            // deletes are the ones nobody has reported on in `keep` — not a slow one still in flight.
            ledger.collect(now, keep);
            ledger.opened(Transfer.beginning(
                    push.transferId(),
                    tenant,
                    agent.id(),
                    FileDirection.PUSH,
                    push.rootId(),
                    push.relativePath(),
                    push.sizeBytes(),
                    push.sha256().toHex(),
                    now));
        });

        Pushed pushed;
        try {
            pushed = transfers.push(agent, push);
        } catch (RuntimeException failure) {
            String refused = TransferRecorder.failureFact(failure);
            recorder.record(
                    tenant,
                    caller,
                    FINISH_ACTION,
                    push.transferId(),
                    detailPrefix(push),
                    refused,
                    now,
                    () -> ledger.finished(
                            tenant, push.transferId(), TransferRecorder.failedState(failure), 0, null, refused, now));
            return Failures.rethrow(failure);
        }

        String finished = "outcome=ok sizeBytes=" + pushed.sizeBytes() + " sha256="
                + pushed.sha256().toHex();
        recorder.record(
                tenant,
                caller,
                FINISH_ACTION,
                push.transferId(),
                detailPrefix(push),
                finished,
                now,
                () -> ledger.finished(
                        tenant,
                        push.transferId(),
                        State.COMPLETED,
                        pushed.sizeBytes(),
                        new Verified(pushed.sizeBytes(), pushed.sha256().toHex()),
                        finished,
                        now));
        return pushed;
    }

    /** The structural half of every detail this transfer writes; the outcome fragment follows it. */
    private static String detailPrefix(FilePush push) {
        return "root=" + push.rootId() + " path=" + push.relativePath() + " replace=" + push.replaceExisting();
    }
}
