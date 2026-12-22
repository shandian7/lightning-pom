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
 * Starts one service's process (M14-3). Unlike a definition write, a state change needs a live machine: an
 * unreachable agent is a 503, not a recorded intent. A manual start also clears the agent's crash window, which
 * is how a FAILED service is brought back (the agent owns that rule, M14-2).
 */
public final class StartServiceUseCase {

    private static final System.Logger LOG = System.getLogger(StartServiceUseCase.class.getName());

    public static final Action ACTION = Action.MANAGE_SERVICES;

    public static final String VERB = "service.start";

    private final ServiceDefinitionStore definitions;
    private final AgentStore agents;
    private final ServiceGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public StartServiceUseCase(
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

    public void start(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        ServiceControl.perform(
                caller,
                tenant,
                id,
                ServiceAction.START,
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
