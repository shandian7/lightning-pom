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
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.DockerImageRef;
import java.time.Instant;

/**
 * Deletes one image from one machine. Audited after the engine accepted it, like the container actions:
 * a refused removal leaves no event because nothing changed. The acceptance is also why a rolled-back
 * append cannot recall it: the layers are gone while the chain says nothing, so the loss keeps the shared
 * evidence - a structured WARN and one tick of {@link AuditGapCounter}, with the method returning normally.
 */
public final class RemoveImageUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER;

    public static final String VERB = "docker.image.remove";

    private static final System.Logger LOG = System.getLogger(RemoveImageUseCase.class.getName());

    private final AgentStore agents;
    private final DockerGateway gateways;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public RemoveImageUseCase(AgentStore agents, DockerGateway gateways, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(agents, gateways, audit, unitOfWork, new AuditGapCounter());
    }

    public RemoveImageUseCase(
            AgentStore agents,
            DockerGateway gateways,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.agents = agents;
        this.gateways = gateways;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    public void remove(Principal caller, TenantId tenant, AgentId agentId, String image, boolean force, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        DockerImageRef.require(image);
        AgentRecord agent = DockerReadScope.resolve(agents, tenant, agentId);
        gateways.removeImage(agent, image, force);

        String detail = AuditDetails.of("image", image, "force", force);
        try {
            unitOfWork.run(() ->
                    audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.AGENT + agentId, detail, now)));
        } catch (RuntimeException rolledBack) {
            // The engine deleted the image either way; this line is the only evidence the chain lost the row.
            AuditGapSupport.record(
                    auditGaps, LOG, "action=" + VERB + " agentId=" + agentId + " tenant=" + tenant, rolledBack);
        }
    }
}
