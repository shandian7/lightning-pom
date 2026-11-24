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
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.service.ServiceDefinition;
import com.lightningpom.core.service.ServiceDefinitionStore;
import com.lightningpom.core.service.ServiceNotFoundException;
import java.time.Instant;
import java.util.UUID;

/**
 * Clears one service's log files (M14-4). Clearing destroys evidence, so it needs the service name echoed back
 * (the same dangerous-write confirm the definition delete uses) and it is audited with the file count - the
 * output itself never enters the chain, but the act of wiping it does.
 *
 * <p>It acts through the agent and books afterwards, so it carries an {@link AuditGapCounter}: a rolled-back
 * append leaves the files already gone, and that loss is the only thing the chain cannot show.
 */
public final class ClearServiceLogsUseCase {

    private static final System.Logger LOG = System.getLogger(ClearServiceLogsUseCase.class.getName());

    public static final Action ACTION = Action.MANAGE_SERVICES;

    public static final String VERB = "service.logs.clear";

    private final ServiceDefinitionStore definitions;
    private final AgentStore agents;
    private final ServiceGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public ClearServiceLogsUseCase(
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

    public int clear(Principal caller, TenantId tenant, UUID id, String confirmName, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        ServiceDefinition definition =
                definitions.find(tenant, id).orElseThrow(() -> new ServiceNotFoundException("no such service"));
        if (confirmName == null || !confirmName.equals(definition.name())) {
            throw new IllegalArgumentException("confirmName must echo the service name");
        }
        AgentRecord agent = agents.findById(tenant, new AgentId(definition.agentId()))
                .orElseThrow(() -> new ServiceNotFoundException("no such service"));
        int cleared = gateway.clearLogs(agent, id.toString());
        String detail = AuditDetails.of("name", definition.name(), "files", Integer.toString(cleared));
        try {
            unitOfWork.run(() ->
                    audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.SERVICE + id, detail, now)));
        } catch (RuntimeException rolledBack) {
            auditGaps.record();
            LOG.log(
                    System.Logger.Level.ERROR,
                    "AUDIT_GAP action=" + VERB + " serviceId=" + id + " tenant=" + tenant
                            + " cause=" + rolledBack.getClass().getSimpleName()
                            + " chainCheckCannotDetect=true");
        }
        return cleared;
    }
}
