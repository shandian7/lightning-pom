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
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.ServiceAction;
import java.time.Instant;
import java.util.UUID;

/** Stops one service's process. A stop needs a live machine; the agent cancels any pending restart. */
public final class StopServiceUseCase {

    private static final System.Logger LOG = System.getLogger(StopServiceUseCase.class.getName());

    public static final Action ACTION = Action.MANAGE_SERVICES;

    public static final String VERB = "service.stop";

    private final ServiceDefinitionStore definitions;
    private final AgentStore agents;
    private final ServiceGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public StopServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.definitions = definitions;
        this.agents = agents;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    public void stop(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        ServiceDefinition definition =
                definitions.find(tenant, id).orElseThrow(() -> new ServiceNotFoundException("no such service"));
        AgentRecord agent = agents.findById(tenant, new AgentId(definition.agentId()))
                .orElseThrow(() -> new ServiceNotFoundException("no such service"));
        gateway.control(agent, id.toString(), ServiceAction.STOP);
        String detail = AuditDetails.of("name", definition.name(), "state", "STOPPED");
        try {
            unitOfWork.run(() ->
                    audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.SERVICE + id, detail, now)));
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps, LOG, "action=" + VERB + " serviceId=" + id + " tenant=" + tenant, rolledBack);
        }
    }
}
