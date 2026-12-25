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
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerContainerAction;
import java.time.Instant;

/**
 * Starts, stops, restarts, pauses, unpauses or removes one container.
 *
 * <p>One verb per action rather than one {@code docker.container.change}: the chain is read to answer "who
 * stopped that", and a generic verb would push the distinction into a detail string nobody filters on. The
 * detail therefore carries only the container the action was about.
 *
 * <p>Audited after the engine accepted the action, the same order command dispatch uses: a refused request
 * leaves no event, because nothing on the machine changed. The reverse of that order is the dispatch gap: the
 * transition stands when the append rolls back, so the loss keeps the shared evidence - the result still
 * returns, one tick of {@link AuditGapCounter} lands, and a structured WARN is the only line the loss leaves.
 */
public final class ChangeContainerStateUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER;

    public static final String START_ACTION = "docker.container.start";
    public static final String STOP_ACTION = "docker.container.stop";
    public static final String RESTART_ACTION = "docker.container.restart";
    public static final String PAUSE_ACTION = "docker.container.pause";
    public static final String UNPAUSE_ACTION = "docker.container.unpause";
    public static final String REMOVE_ACTION = "docker.container.remove";

    private static final System.Logger LOG = System.getLogger(ChangeContainerStateUseCase.class.getName());

    private final AgentStore agents;
    private final DockerGateway gateways;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public ChangeContainerStateUseCase(
            AgentStore agents, DockerGateway gateways, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(agents, gateways, audit, unitOfWork, new AuditGapCounter());
    }

    public ChangeContainerStateUseCase(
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

    public void change(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            DockerContainerAction action,
            String containerId,
            boolean force,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        DockerActionRequest.requireContainerId(containerId);
        if (force && action != DockerContainerAction.REMOVE) {
            throw new IllegalArgumentException("force is only meaningful when removing a container");
        }

        AgentRecord agent = DockerReadScope.resolve(agents, tenant, agentId);
        gateways.act(agent, action, containerId, force);

        String detail = AuditDetails.checked("container=" + containerId + (force ? " force=true" : ""));
        try {
            unitOfWork.run(() -> audit.append(
                    AuditEvent.of(tenant, caller.id(), verb(action), AuditTargets.AGENT + agentId, detail, now)));
        } catch (RuntimeException rolledBack) {
            // The engine accepted the transition either way; this line is the only evidence the chain lost
            // the row.
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + verb(action) + " agentId=" + agentId + " container=" + containerId + " tenant="
                            + tenant,
                    rolledBack);
        }
    }

    /** Exposed so the vocabulary inventory and the tests read the same table the code uses. */
    static String verb(DockerContainerAction action) {
        return switch (action) {
            case START -> START_ACTION;
            case STOP -> STOP_ACTION;
            case RESTART -> RESTART_ACTION;
            case PAUSE -> PAUSE_ACTION;
            case UNPAUSE -> UNPAUSE_ACTION;
            case REMOVE -> REMOVE_ACTION;
        };
    }
}
