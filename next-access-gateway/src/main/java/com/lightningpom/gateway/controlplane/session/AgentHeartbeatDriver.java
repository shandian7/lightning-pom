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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.session.DecodedFrame;
import java.time.Instant;
import java.util.List;
import org.springframework.web.socket.WebSocketSession;

/** Heartbeat reconciliation, command-abort delivery and lease renewal for authenticated agents. */
final class AgentHeartbeatDriver {

    private final AgentSessionHandler handler;
    private final AgentSessionLifecycle lifecycle;

    AgentHeartbeatDriver(AgentSessionHandler handler, AgentSessionLifecycle lifecycle) {
        this.handler = handler;
        this.lifecycle = lifecycle;
    }

    void heartbeat(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            lifecycle.reject(transport, ErrorCode.UNAUTHORIZED, "heartbeat before authentication");
            return;
        }
        Heartbeat beat = handler.codec.body(frame, Heartbeat.class);
        // The list is an answer about work this instance asked for: a command the machine says it is no
        // longer running has no result coming, so the parked dispatch is given up on rather than left to
        // report "the machine is slow" when its own deadline expires. Agents that never advertised the
        // report are left on that deadline (AgentSession.reconcile).
        session.reconcile(beat.runningCommands());
        deliverFiledAborts(session, beat.runningCommands());
        // Mirrored for the other instances to read. Gated on the same advertisement as reconciliation,
        // because an agent that predates the field reports an empty list every beat and mirroring that
        // would say the machine is idle when it only never learned to say otherwise.
        if (session.reportsRunningCommands()) {
            Instant at = Instant.now();
            handler.running.report(session.agent().tenant(), session.agent().id(), beat.runningCommands(), at);
            // Aging the mirror on a beat, not on a timer: rows for a machine that stopped beating outright are
            // the only ones the set-difference above cannot reach, and any live agent's beat prunes them
            // fleet-wide. A fleet with no beats at all has nobody to read the list either.
            handler.running.collect(at, RunningCommandStore.REPORT_KEEP);
        }
        // Close pushes the machine says it published but whose driver died before the terminal. Gated on the
        // same advertisement as the command mirror: an agent that predates the field reports none, and
        // reconciling that would close nothing rather than guessing the machine has no orphans.
        if (session.reportsCompletedTransfers()) {
            handler.transferReconciler.reconcile(
                    session.agent().tenant(), session.agent().id(), beat.completedTransfers(), Instant.now());
        }
        AgentRecord agent = session.agent();
        AgentSessionRegistry.Route route = session.route();
        Instant now = Instant.now();
        boolean alive;
        try {
            alive = handler.registry.heartbeat(
                    route.tenant(),
                    route.agent(),
                    route.sessionId(),
                    route.ownerInstanceId(),
                    route.generation(),
                    route.revocationEpoch(),
                    now,
                    now.plusMillis(lifecycle.authenticatedIdleTimeoutMillis()));
        } catch (RuntimeException _) {
            session.closeForPolicyReason("session state unavailable");
            return;
        }
        if (!alive) {
            session.closeForPolicyReason("session revoked or replaced");
            return;
        }
        session.send(
                MsgType.HEARTBEAT,
                new Heartbeat(
                        beat.uptimeMillis(),
                        beat.agentProtocolVersion(),
                        beat.runningCommands(),
                        beat.completedTransfers()));
    }

    /**
     * Sends the stop instructions this machine's own report makes due, one frame per command it says it is
     * running and an operator has filed against.
     *
     * <p>The trigger is the reported list rather than this session's own waiting map, and that difference is
     * the whole point: a command whose result frame was lost stops being awaited while the process keeps
     * running on the customer's machine. Reading only {@code isDriving} would leave such a command unreachable
     * — the documented limit of aborting without a ledger. The machine's report is the broader question.
     *
     * <p>An agent that never advertised the capability is skipped rather than sent a frame it would ignore,
     * because silence would then look like delivery. Filing is allowed on any instance; only this one knows
     * what its peer advertised.
     */
    private void deliverFiledAborts(AgentSession session, List<String> running) {
        if (running.isEmpty() || !session.supportsCommandAbort()) {
            return;
        }
        TenantId tenant = session.agent().tenant();
        for (String commandId : running) {
            if (commandId.length() > CommandAbortStore.MAX_COMMAND_ID_CHARS) {
                continue;
            }
            if (session.alreadyAborted(commandId)) {
                continue;
            }
            handler.aborts
                    .find(tenant, commandId)
                    // Only a pending row is a request still to honour. A delivered one stays as evidence, and
                    // without this filter every later heartbeat would send the same stop again.
                    .filter(filed -> filed.state() == CommandAbortStore.InstructionState.PENDING)
                    .ifPresent(filed -> {
                        // Sent first, then marked: losing the mark leaves a row another instance may consume
                        // and send twice, which an agent answers with its own "no running command" refusal.
                        // Marking first would let a failed send take the instruction with it, and the
                        // operator's request would vanish without anything ever reaching the machine.
                        if (filed.ackRequired()) {
                            session.sendAbort(
                                    commandId,
                                    filed.reason(),
                                    filed.runId(),
                                    filed.stageRunId(),
                                    filed.attempt(),
                                    filed.ackToken(),
                                    true);
                        } else {
                            session.sendAbort(commandId, filed.reason());
                        }
                        handler.aborts.markDelivered(tenant, commandId, Instant.now());
                    });
        }
    }
}
