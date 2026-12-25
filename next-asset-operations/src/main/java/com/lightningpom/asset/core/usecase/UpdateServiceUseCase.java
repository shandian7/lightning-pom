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
import com.lightningpom.asset.core.service.ServiceNotFoundException;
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
 * Edits one service definition. The version moves forward so the agent can refuse a stale frame; the
 * service stays on its agent. The envelope is replaced wholesale and the new definition is delivered
 * best-effort, the same offline-tolerant shape as create.
 */
public final class UpdateServiceUseCase {

    public static final Action ACTION = Action.MANAGE_SERVICES;

    public static final String VERB = "service.update";

    private final ServiceDefinitionStore definitions;
    private final ServiceEnvironmentCipher cipher;
    private final AgentStore agents;
    private final ServiceGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final ScriptStore scripts;

    public UpdateServiceUseCase(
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

    public ServiceDefinition update(Principal caller, TenantId tenant, UUID id, ServiceDraft draft, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        ServiceUseCaseSupport.requireScriptInTenant(scripts, tenant, draft.scriptId());
        ServiceDefinition existing =
                definitions.find(tenant, id).orElseThrow(() -> new ServiceNotFoundException("no such service"));
        if (!draft.agentId().equals(existing.agentId())) {
            throw new IllegalArgumentException("a service cannot move to another agent; delete and recreate it");
        }
        ServiceDefinitionPayload payload = draft.payload(id.toString(), existing.version() + 1);
        AgentRecord agent = agents.findById(tenant, new AgentId(existing.agentId()))
                .orElseThrow(() -> new IllegalArgumentException("no such agent in this tenant"));
        SealedSecret environment = draft.environment().isEmpty() ? null : cipher.seal(draft.environment());
        ServiceDefinition updated = existing.updated(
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
                caller.id(),
                now);
        String detail = AuditDetails.of(
                "name", updated.name(),
                "mode", updated.runMode().name(),
                "version", Long.toString(updated.version()));
        unitOfWork.run(() -> {
            definitions.update(updated);
            audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.SERVICE + id, detail, now));
            return null;
        });
        try {
            gateway.deliverDefinition(agent, payload);
        } catch (AgentUnreachableException offline) {
            // The row stands; the reconcile on the agent's next connect delivers it.

            System.getLogger(UpdateServiceUseCase.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", offline);
        }
        return updated;
    }
}
