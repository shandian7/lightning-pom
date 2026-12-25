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
import com.lightningpom.protocol.SwarmServiceSpec;
import java.time.Instant;

/**
 * Creates a whole Swarm service or rewrites one from its whole specification.
 *
 * <p>Two verbs rather than one {@code docker.swarm.service.upsert}: the chain is read to answer "who created
 * that" and "who rewrote that", and a generic verb would hide the distinction in a detail string nobody
 * filters on. The detail carries only the service and its name - the name an operator recognises - and no
 * field of the spec: a volume path, an env value and a command are customer content, which the chain never
 * holds.
 *
 * <p>Audited after the engine accepted the change, the same order the other Docker writes use. A refused
 * upsert leaves no event because nothing changed; an append that rolls back after acceptance ticks {@link
 * AuditGapCounter} and writes one structured warning, because the change stands and the only shared evidence
 * of it is now the log line.
 */
public final class UpsertSwarmServiceUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER_SWARM_SERVICE;

    public static final String CREATE_ACTION = "docker.swarm.service.create";
    public static final String UPDATE_ACTION = "docker.swarm.service.update";

    private static final System.Logger LOG = System.getLogger(UpsertSwarmServiceUseCase.class.getName());

    private final AgentStore agents;
    private final DockerSwarmGateway gateways;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public UpsertSwarmServiceUseCase(
            AgentStore agents, DockerSwarmGateway gateways, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(agents, gateways, audit, unitOfWork, new AuditGapCounter());
    }

    public UpsertSwarmServiceUseCase(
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
     * Applies one create or rewrite after authorising it on both the tenant and the row. {@code serviceId ==
     * null} means create; the engine's assigned id comes back so a caller can read the new service.
     *
     * @return the service id the engine now owns
     */
    public String upsert(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            SwarmServiceSpec spec,
            String serviceId,
            long version,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);

        String id = gateways.upsertService(DockerReadScope.resolve(agents, tenant, agentId), spec, serviceId, version);

        String verb = serviceId == null ? CREATE_ACTION : UPDATE_ACTION;
        String detail = AuditDetails.of("service", id, "name", spec.name());
        try {
            unitOfWork.run(() ->
                    audit.append(AuditEvent.of(tenant, caller.id(), verb, AuditTargets.AGENT + agentId, detail, now)));
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + verb + " agentId=" + agentId + " service=" + id + " tenant=" + tenant,
                    rolledBack);
        }
        return id;
    }

    /** Exposed so the vocabulary inventory and the tests read the same table the code uses. */
    static String verb(boolean create) {
        return create ? CREATE_ACTION : UPDATE_ACTION;
    }
}
