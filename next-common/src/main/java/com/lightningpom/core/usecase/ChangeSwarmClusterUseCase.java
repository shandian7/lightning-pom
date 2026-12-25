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
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmServiceAction;
import java.time.Instant;

/**
 * The cluster's own lifecycle: init, join, leave, and removing or changing a node.
 *
 * <p>Owner-only ({@link Action#MANAGE_DOCKER_SWARM_CLUSTER}). The service action is the daily-operations door;
 * this one changes who the fleet is, so an account that may restart a container may not dissolve the cluster
 * that runs it.
 *
 * <p>One verb per action, because the chain is read to answer "who took this node out" and a generic
 * {@code docker.swarm.cluster.change} would push the distinction into a detail nobody filters on. The detail
 * carries the node and the fields that changed, never the join token: the token is a credential, and a chain
 * row that carried it would be a second copy of a secret. The destructive echo fields travel in the request
 * and are checked by the agent next to the engine, so they are not chain content either.
 *
 * <p>Audited after the engine accepted the action, the same order every other write uses: a refused request
 * leaves no event, because nothing on the machine changed. The reverse is the dispatch gap - the action stands
 * when the append rolls back, so the loss keeps the shared evidence and a structured WARN is the only line it
 * leaves.
 */
public final class ChangeSwarmClusterUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER_SWARM_CLUSTER;

    public static final String INIT_ACTION = "docker.swarm.init";
    public static final String JOIN_ACTION = "docker.swarm.join";
    public static final String LEAVE_ACTION = "docker.swarm.leave";
    public static final String NODE_UPDATE_ACTION = "docker.swarm.node.update";
    public static final String NODE_REMOVE_ACTION = "docker.swarm.node.remove";

    private static final System.Logger LOG = System.getLogger(ChangeSwarmClusterUseCase.class.getName());

    private final AgentStore agents;
    private final DockerSwarmGateway gateways;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public ChangeSwarmClusterUseCase(
            AgentStore agents, DockerSwarmGateway gateways, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(agents, gateways, audit, unitOfWork, new AuditGapCounter());
    }

    public ChangeSwarmClusterUseCase(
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
     * Applies one cluster action after authorising it on both the tenant and the row. The action's argument
     * shape was checked by the wire record; the two echoes only the engine can confirm are checked by the
     * agent, because a control plane that kept its own copy of the swarm id or the node list would be a second
     * truth that drifts.
     */
    public void change(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            SwarmServiceAction action,
            SwarmClusterActionArgs args,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        if (!action.isCluster()) {
            throw new IllegalArgumentException(action + " is not a cluster action");
        }
        // The wire record repeats this on the agent; the control plane applies it first so a direct API
        // caller gets its 400 before any machine is asked.
        args.validateFor(action);

        gateways.changeCluster(DockerReadScope.resolve(agents, tenant, agentId), action, args);

        try {
            unitOfWork.run(() -> audit.append(AuditEvent.of(
                    tenant, caller.id(), verb(action), AuditTargets.AGENT + agentId, auditDetail(action, args), now)));
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps, LOG, "action=" + verb(action) + " agentId=" + agentId + " tenant=" + tenant, rolledBack);
        }
    }

    /**
     * The detail each cluster action books. A switch expression, so an action added to the wire enum without
     * a row here fails to compile instead of silently recording an empty detail.
     */
    private static String auditDetail(SwarmServiceAction action, SwarmClusterActionArgs args) {
        return switch (action) {
            case INIT -> AuditDetails.of("force", Boolean.TRUE.equals(args.force()));
            case JOIN -> AuditDetails.of("count", args.remoteAddrs().size());
            case LEAVE -> AuditDetails.of("force", args.force());
            case REMOVE_NODE -> AuditDetails.of("node", args.nodeId());
            case UPDATE_NODE -> updateNodeDetail(args);
            default -> throw new IllegalArgumentException(action + " is not a cluster action");
        };
    }

    /** The node edit records only the halves that were asked for; a null field was not being changed. */
    private static String updateNodeDetail(SwarmClusterActionArgs args) {
        if (args.availability() != null && args.role() != null) {
            return AuditDetails.of("node", args.nodeId(), "availability", args.availability(), "role", args.role());
        }
        return args.availability() != null
                ? AuditDetails.of("node", args.nodeId(), "availability", args.availability())
                : AuditDetails.of("node", args.nodeId(), "role", args.role());
    }

    /** Exposed so the vocabulary inventory and the tests read the same table the code uses. */
    static String verb(SwarmServiceAction action) {
        return switch (action) {
            case INIT -> INIT_ACTION;
            case JOIN -> JOIN_ACTION;
            case LEAVE -> LEAVE_ACTION;
            case REMOVE_NODE -> NODE_REMOVE_ACTION;
            case UPDATE_NODE -> NODE_UPDATE_ACTION;
            default -> throw new IllegalArgumentException(action + " is not a cluster action");
        };
    }
}
