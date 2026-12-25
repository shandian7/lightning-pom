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

import com.lightningpom.asset.core.transfer.PullSpoolReconciler;
import com.lightningpom.asset.core.transfer.SpoolLeftoverSource;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.TransferLedger.State;
import com.lightningpom.core.port.TransferLedger.Transfer;
import com.lightningpom.core.port.TransferLedger.Verified;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Takes one file off one managed machine, and records that it happened.
 *
 * <p>A pull is on the chain for a reason that cuts against this project's "reads do not write" rule: the
 * object of a pull is content on a customer's machine, and content crossing the management boundary is the
 * fact somebody will later need. The rule it is weighed against exists to stop anyone with read access from
 * growing an undeletable store, and that cost is paid here on purpose — two events per pull, forever.
 *
 * <p>The shape is {@link PushFileUseCase}'s on purpose. The two directions disagree about only one thing:
 * who knows the size and digest of the bytes. In a push the control plane holds them and declares them up
 * front; in a pull the agent declares them and the receiving spool refuses to publish anything that does not
 * match, so the numbers in the finish event arrived from the far end and were verified on the way in.
 *
 * <p>That asymmetry shows in the ledger row: at open a pull honestly has no size and no digest to record,
 * because nobody on this side has seen the file yet. Recording zeroes and an empty digest is the truthful
 * answer, and the real numbers land on the same row when it closes.
 */
public final class PullFileUseCase {

    public static final String START_ACTION = "file.pull.start";
    public static final String FINISH_ACTION = "file.pull.finish";

    private final AgentStore agents;
    private final FilePullGateway transfers;
    private final TransferRecorder recorder;
    private final TransferLedger ledger;
    private final SpoolLeftoverSource leftovers;
    private final PullSpoolReconciler reconciler;
    /**
     * How long a row may go untouched before starting a transfer retires it — the same window
     * the transfer itself was given, so the deployment has one knob, not two.
     */
    private final Duration keep;
    /** Owned here so the audit-gap rule reads this class the way it reads the other gateway-backed use cases. */
    private final AuditGapCounter auditGaps;

    public PullFileUseCase(
            AgentStore agents,
            FilePullGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            SpoolLeftoverSource leftovers,
            PullSpoolReconciler reconciler,
            Duration keep) {
        this(agents, transfers, audit, ledger, unitOfWork, leftovers, reconciler, keep, new AuditGapCounter());
    }

    public PullFileUseCase(
            AgentStore agents,
            FilePullGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            SpoolLeftoverSource leftovers,
            PullSpoolReconciler reconciler,
            Duration keep,
            AuditGapCounter auditGaps) {
        this.agents = agents;
        this.transfers = transfers;
        this.auditGaps = Objects.requireNonNull(auditGaps, "auditGaps");
        this.recorder = new TransferRecorder(audit, unitOfWork, auditGaps);
        this.ledger = ledger;
        this.leftovers = Objects.requireNonNull(leftovers, "leftovers");
        this.reconciler = Objects.requireNonNull(reconciler, "reconciler");
        this.keep = Objects.requireNonNull(keep, "keep");
    }

    public Pulled pull(Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.PULL_FILE, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.PULL_FILE, ResourceType.AGENT, tenant, id.value(), null);

        AgentRecord agent = AgentScope.requireActive(agents, tenant, id);

        return drive(caller, tenant, agent, pull, now);
    }

    /**
     * The same pull, addressed to a build runner instead of a managed machine.
     *
     * <p>It exists because {@link AgentScope#requireActive} refuses a RUNNER row on purpose: nothing in the
     * dispatch, file, terminal or Docker surface may be asked of a runner. A runner does serve one read-only
     * tree - the artifacts a release reads - and refusing it here would make the second hop
     * impossible for the one row the build domain actually has. The lookup therefore allows the kind and
     * keeps the two refusals that still apply: no such row for this tenant, or a revoked one.
     *
     * <p>Nothing else differs: the same audit pair, the same ledger rows and the same spool reconciliation.
     * The file root the runner serves is read-only by its own configuration, so this entry cannot be used to
     * write through a runner even though it names the same machine.
     */
    public Pulled pullFromRunner(Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.PULL_FILE, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.PULL_FILE, ResourceType.AGENT, tenant, id.value(), null);

        AgentRecord agent = AgentScope.lookup(agents, tenant, id);
        if (agent.isRevoked()) {
            throw new AgentUnreachableException("agent " + agent.name() + " is revoked");
        }
        return drive(caller, tenant, agent, pull, now);
    }

    private Pulled drive(Principal caller, TenantId tenant, AgentRecord agent, FilePull pull, Instant now) {
        // A pull is the only entry that writes this spool, so it is also the moment to close what an earlier
        // driver left behind: no timer, and the leftovers are asked for before the sweep deletes them.
        // Housekeeping is isolated: a spool that cannot be read, or one leftover whose close fails, must not
        // block the transfer this call is about. The row stays IN_FLIGHT and the next pull retries it.
        try {
            reconcileSpool(now);
        } catch (RuntimeException spoolFailure) {
            // swallow: the pull's own start event follows and will surface a database that is genuinely unavailable.

            System.getLogger(PullFileUseCase.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", spoolFailure);
        }

        recorder.record(
                tenant,
                caller,
                START_ACTION,
                pull.transferId(),
                detailPrefix(pull),
                "outcome=started sizeBytes=undeclared",
                now,
                () -> {
                    // The same hygiene push does, and for the same reason: nobody else calls it. The gateway
                    // this step is about to enter already takes back what an interrupted download left in the
                    // spool, so retiring the ledger's stale rows here is the mirror image of a rule this
                    // delivery already accepts rather than a new one.
                    ledger.collect(now, keep);
                    ledger.opened(Transfer.beginning(
                            pull.transferId(),
                            tenant,
                            agent.id(),
                            FileDirection.PULL,
                            pull.rootId(),
                            pull.relativePath(),
                            0L,
                            "",
                            now));
                });

        Pulled pulled;
        try {
            pulled = transfers.pull(agent, pull);
        } catch (RuntimeException failure) {
            String refused = TransferRecorder.failureFact(failure);
            recorder.record(
                    tenant,
                    caller,
                    FINISH_ACTION,
                    pull.transferId(),
                    detailPrefix(pull),
                    refused,
                    now,
                    () -> ledger.finished(
                            tenant, pull.transferId(), TransferRecorder.failedState(failure), 0, null, refused, now));
            throw failure;
        }

        String finished = "outcome=ok sizeBytes=" + pulled.sizeBytes() + " sha256="
                + pulled.sha256().toHex();
        recorder.record(
                tenant,
                caller,
                FINISH_ACTION,
                pull.transferId(),
                detailPrefix(pull),
                finished,
                now,
                () -> ledger.finished(
                        tenant,
                        pull.transferId(),
                        State.COMPLETED,
                        pulled.sizeBytes(),
                        new Verified(pulled.sizeBytes(), pulled.sha256().toHex()),
                        finished,
                        now));
        return pulled;
    }

    /** The structural half of every detail this transfer writes; the outcome fragment follows it. */
    private static String detailPrefix(FilePull pull) {
        return "root=" + pull.rootId() + " path=" + pull.relativePath();
    }

    private void reconcileSpool(Instant now) {
        reconciler.reconcile(leftovers.leftovers(now, this::stillInFlight), now);
    }

    private boolean stillInFlight(String transferId) {
        return ledger.findById(transferId)
                .filter(row -> row.state() == TransferLedger.State.IN_FLIGHT)
                .isPresent();
    }
}
