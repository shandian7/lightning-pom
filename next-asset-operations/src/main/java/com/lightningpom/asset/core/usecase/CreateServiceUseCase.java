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

import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.asset.core.service.ServiceDefinition;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.asset.core.service.ServiceDraft;
import com.lightningpom.asset.core.service.ServiceEnvironmentCipher;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.SealedSecret;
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
import com.lightningpom.protocol.ServiceDefinitionPayload;
import java.time.Instant;
import java.util.UUID;

/**
 * Records one constant service and tells its agent. The control plane is the truth: the row is stored
 * and audited first, and the definition frame is delivered best-effort — an offline agent keeps the row for the
 * reconcile on its next connect rather than failing the write. The environment is sealed before anything is
 * stored; the frame carries the opened values to the agent alone.
 */
public final class CreateServiceUseCase {

    public static final Action ACTION = Action.MANAGE_SERVICES;

    public static final String VERB = "service.create";

    private final ServiceDefinitionStore definitions;
    private final ServiceEnvironmentCipher cipher;
    private final AgentStore agents;
    private final ServiceGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final ScriptStore scripts;

    public CreateServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            ScriptStore scripts) {
        this.definitions = definitions;
        this.cipher = cipher;
        this.agents = agents;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.scripts = scripts;
    }

    public ServiceDefinition create(Principal caller, TenantId tenant, ServiceDraft draft, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        ServiceUseCaseSupport.requireScriptInTenant(scripts, tenant, draft.scriptId());
        UUID id = UUID.randomUUID();
        ServiceDefinitionPayload payload = draft.payload(id.toString(), 1);
        AgentRecord agent = agents.findById(tenant, new AgentId(draft.agentId()))
                .orElseThrow(() -> new IllegalArgumentException("no such agent in this tenant"));
        SealedSecret environment = draft.environment().isEmpty() ? null : cipher.seal(draft.environment());
        ServiceDefinition definition = new ServiceDefinition(
                id,
                tenant,
                draft.agentId(),
                draft.name(),
                draft.runMode(),
                draft.mainClass(),
                draft.jvmArgs(),
                draft.args(),
                draft.command(),
                draft.scriptId(),
                draft.workingDirectory(),
                environment,
                draft.restartPolicy(),
                draft.autoStart(),
                draft.logMaxBytes(),
                draft.logKeepFiles(),
                draft.probe(),
                1,
                caller.id(),
                now,
                caller.id(),
                now);
        String detail = AuditDetails.of(
                "name", definition.name(),
                "agentId", definition.agentId().toString(),
                "mode", definition.runMode().name(),
                "version", Long.toString(definition.version()));
        unitOfWork.run(() -> {
            definitions.create(definition);
            audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.SERVICE + id, detail, now));
            return null;
        });
        deliverQuietly(agent, payload);
        return definition;
    }

    private void deliverQuietly(AgentRecord agent, ServiceDefinitionPayload payload) {
        try {
            gateway.deliverDefinition(agent, payload);
        } catch (AgentUnreachableException offline) {
            // The row stands; the reconcile on the agent's next connect delivers it.

            System.getLogger(CreateServiceUseCase.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", offline);
        }
    }
}
