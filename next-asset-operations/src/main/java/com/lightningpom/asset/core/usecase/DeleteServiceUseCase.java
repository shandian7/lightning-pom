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

import com.lightningpom.asset.core.service.ServiceDefinition;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.asset.core.service.ServiceNotFoundException;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.service.ServiceRuntimeStore;
import java.time.Instant;
import java.util.UUID;

/**
 * Forgets one service. Deleting needs the service name echoed back, the same dangerous-write confirm
 * the file and Swarm faces use. The definition row and its runtime mirror go together; the agent is told to
 * stop and forget best-effort, and a delete while the agent is offline is reconciled on its next connect.
 */
public final class DeleteServiceUseCase {

    public static final Action ACTION = Action.MANAGE_SERVICES;

    public static final String VERB = "service.delete";

    private final ServiceDefinitionStore definitions;
    private final ServiceRuntimeStore runtimes;
    private final AgentStore agents;
    private final ServiceGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceRuntimeStore runtimes,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.definitions = definitions;
        this.runtimes = runtimes;
        this.agents = agents;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public void delete(Principal caller, TenantId tenant, UUID id, String confirmName, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        ServiceDefinition existing =
                definitions.find(tenant, id).orElseThrow(() -> new ServiceNotFoundException("no such service"));
        if (confirmName == null || !confirmName.equals(existing.name())) {
            throw new IllegalArgumentException("confirmName must echo the service name");
        }
        String detail = AuditDetails.of(
                "name", existing.name(), "mode", existing.runMode().name());
        unitOfWork.run(() -> {
            if (!definitions.delete(tenant, id)) {
                throw new ServiceNotFoundException("no such service");
            }
            runtimes.delete(tenant, id);
            audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.SERVICE + id, detail, now));
            return null;
        });
        agents.findById(tenant, new AgentId(existing.agentId())).ifPresent(agent -> {
            try {
                gateway.deleteDefinition(agent, id.toString(), existing.version() + 1);
            } catch (AgentUnreachableException offline) {
                // The row is gone; the reconcile on the agent's next connect tells it to forget.

                System.getLogger(DeleteServiceUseCase.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", offline);
            }
        });
    }
}
