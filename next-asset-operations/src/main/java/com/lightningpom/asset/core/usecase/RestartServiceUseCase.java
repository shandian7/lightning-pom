package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.ServiceAction;
import java.time.Instant;
import java.util.UUID;

/**
 * Restarts one service's process (M14-3). This is the manual clear of the crash window: a service the agent
 * stopped in FAILED comes back because the operator asked, and the agent zeroes its window on a manual restart.
 */
public final class RestartServiceUseCase {

    private static final System.Logger LOG = System.getLogger(RestartServiceUseCase.class.getName());

    public static final Action ACTION = Action.MANAGE_SERVICES;

    public static final String VERB = "service.restart";

    private final ServiceDefinitionStore definitions;
    private final AgentStore agents;
    private final ServiceGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public RestartServiceUseCase(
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

    public void restart(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        ServiceControl.perform(
                caller,
                tenant,
                id,
                ServiceAction.RESTART,
                VERB,
                definitions,
                agents,
                gateway,
                audit,
                unitOfWork,
                auditGaps,
                now);
    }
}
