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
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;

/**
 * Stops an agent being managed any further.
 *
 * <p>The row survives: revocation writes a timestamp rather than deleting, because the audit chain
 * refers to agents by id and a machine that stops being managed still has to appear in the record of
 * what was done to it.
 *
 * <p>Two things refuse a revoked agent afterwards, and both matter. A new handshake is rejected by the
 * session handler on the enrolled key, and a new command is rejected here. The live session is closed
 * last and outside the transaction, in the same shape {@link DispatchCommandUseCase} uses: the
 * revocation is true the moment it is committed, and failing to tear a socket down is not a reason to
 * roll an operator's decision back.
 */
public final class RevokeAgentUseCase {

    public static final String ACTION = "agent.revoke";

    private final AgentStore agents;
    private final CommandGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AgentSessionRegistry sessions;

    public RevokeAgentUseCase(AgentStore agents, CommandGateway gateway, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(agents, gateway, audit, unitOfWork, null);
    }

    public RevokeAgentUseCase(
            AgentStore agents,
            CommandGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AgentSessionRegistry sessions) {
        this.agents = agents;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.sessions = sessions;
    }

    public AgentRecord revoke(Principal caller, TenantId tenant, AgentId id, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.REVOKE_AGENT, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.REVOKE_AGENT, ResourceType.AGENT, tenant, id.value(), null);

        AgentRecord agent = AgentScope.lookup(agents, tenant, id);

        unitOfWork.run(() -> {
            agents.markRevoked(tenant, id, now);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    ACTION,
                    AuditTargets.AGENT + id,
                    AuditDetails.of("name", agent.name(), "alreadyRevoked", agent.isRevoked()),
                    now));
            if (sessions != null) {
                sessions.revoked(tenant, id, "revoked by " + caller.id(), now);
            }
            return null;
        });

        gateway.disconnect(id, "revoked by " + caller.id());

        return agent.revokedAt(now);
    }
}
