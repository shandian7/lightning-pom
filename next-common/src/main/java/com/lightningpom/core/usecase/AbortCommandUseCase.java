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
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;

/**
 * Asks that one command be stopped, and records who asked - distinguishing what was delivered from what was
 * merely filed.
 *
 * <p>The gateway is asked before anything is written, which is still the order to follow: a refusal - an
 * agent that never advertised the capability, an id too long to file - must leave the chain untouched, because
 * nothing was asked of anybody. A success now means more. There is now a row to put an
 * instruction on, so the answer is either SENT (this instance holds the session and the frame went out) or FILED
 * (durable, waiting for the instance that holds the session), and the event names which: an operator reading the
 * chain later must not have to guess whether anybody was told.
 *
 * <p>FILED is the one shape where the row can outlive this transaction, because the instruction is written before
 * the chain is. A failed append therefore leaves a request nobody logged. That is the smaller of the two lies - the
 * reverse would log a decision that exists nowhere - and it is why the caller's answer says "recorded" rather than
 * "delivered".
 *
 * <p>The terminal record is still not this use case's to write: whichever thread was parked in {@code dispatch}
 * gets a result with a null exit code and writes {@code command.dispatch} with it, exactly as it does for a
 * timeout. Two events, possibly two instances, one command - the same split a transfer cancel has, with the row in
 * the middle instead of a frame.
 *
 * <p>The ask has already left for the agent when the chain write happens, so a rolled-back append cannot recall
 * it. Like every use case that acts through a gateway and then books the act, the outcome is returned anyway and
 * the loss is one tick of {@link AuditGapCounter} plus a structured WARN - the evidence the chain check cannot see.
 */
public final class AbortCommandUseCase {

    public static final String ACTION = "command.abort";

    private static final System.Logger LOG = System.getLogger(AbortCommandUseCase.class.getName());

    private final AgentStore agents;
    private final CommandGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public AbortCommandUseCase(AgentStore agents, CommandGateway gateway, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(agents, gateway, audit, unitOfWork, new AuditGapCounter());
    }

    public AbortCommandUseCase(
            AgentStore agents,
            CommandGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.agents = agents;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    public CommandGateway.AbortOutcome abort(
            Principal caller, TenantId tenant, AgentId id, String commandId, String reason, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.ABORT_COMMAND, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.ABORT_COMMAND, ResourceType.AGENT, tenant, id.value(), null);

        AgentRecord agent = AgentScope.requireActive(agents, tenant, id);

        String instruction = reason == null || reason.isBlank() ? "no reason given" : reason.trim();
        CommandGateway.AbortOutcome outcome = gateway.abort(agent, commandId, instruction, now);

        try {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(
                        tenant,
                        caller.id(),
                        ACTION,
                        AuditTargets.AGENT + id,
                        AuditDetails.checked("commandId=" + commandId + " outcome=" + outcome + " actor=" + caller.id()
                                + " reason=" + instruction),
                        now));
                return null;
            });
        } catch (RuntimeException rolledBack) {
            // The instruction was filed with the agent either way; this line is the only evidence the chain
            // lost the row.
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + ACTION + " commandId=" + commandId + " agentId=" + id + " tenant=" + tenant,
                    rolledBack);
        }
        return outcome;
    }
}
