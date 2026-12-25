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
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.SwarmServiceAction;
import java.time.Instant;

/**
 * Removes one Swarm service or replaces its image.
 *
 * <p>One verb per action rather than one {@code docker.swarm.service.change}: the chain is read to answer
 * "who deleted that service", and a generic verb would push the distinction into a detail string nobody
 * filters on. The detail carries only the service and the fact that matters for that action - the image for
 * an update, nothing extra for a removal. Neither the operator's confirmation echo nor any image content is
 * a chain key: the echo is an intent, not a result, and the image is already a whitelisted key.
 *
 * <p>Audited after the engine accepted the change, the same order container actions and commands use: a
 * refused request leaves no event, because nothing on the machine changed. The reverse is the dispatch gap -
 * the change stands when the append rolls back, so the loss keeps the shared evidence and a structured WARN
 * is the only line it leaves.
 */
public final class ChangeSwarmServiceUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER_SWARM_SERVICE;

    public static final String REMOVE_ACTION = "docker.swarm.service.remove";
    public static final String IMAGE_UPDATE_ACTION = "docker.swarm.service.image_update";

    private static final System.Logger LOG = System.getLogger(ChangeSwarmServiceUseCase.class.getName());

    private final AgentStore agents;
    private final DockerSwarmGateway gateways;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public ChangeSwarmServiceUseCase(
            AgentStore agents, DockerSwarmGateway gateways, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(agents, gateways, audit, unitOfWork, new AuditGapCounter());
    }

    public ChangeSwarmServiceUseCase(
            AgentStore agents,
            DockerSwarmGateway gateways,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.agents = agents;
        this.gateways = gateways;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    /**
     * Applies one change after authorising it on both the tenant and the row. The action's argument shape is
     * checked by the wire request the controller built; this method checks nothing about the name or version
     * beyond handing them to the gateway, because the engine - not the platform - owns the service's current
     * name and version and is the only one that can confirm either.
     */
    public void change(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            long version,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);

        gateways.changeService(
                DockerReadScope.resolve(agents, tenant, agentId), action, serviceId, confirmName, image, version);

        String detail;
        if (action == SwarmServiceAction.REMOVE) {
            detail = AuditDetails.of("service", serviceId);
        } else {
            detail = AuditDetails.of("service", serviceId, "image", image, "version", version);
        }
        try {
            unitOfWork.run(() -> audit.append(
                    AuditEvent.of(tenant, caller.id(), verb(action), AuditTargets.AGENT + agentId, detail, now)));
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + verb(action) + " agentId=" + agentId + " service=" + serviceId + " tenant=" + tenant,
                    rolledBack);
        }
    }

    /** Exposed so the vocabulary inventory and the tests read the same table the code uses. */
    static String verb(SwarmServiceAction action) {
        return switch (action) {
            case REMOVE -> REMOVE_ACTION;
            case IMAGE_UPDATE -> IMAGE_UPDATE_ACTION;
            default -> throw new IllegalArgumentException(action + " is not a service action");
        };
    }
}
