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
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.service.ServiceDefinition;
import com.lightningpom.core.service.ServiceDefinitionStore;
import com.lightningpom.core.service.ServiceNotFoundException;
import com.lightningpom.protocol.ServiceAction;
import java.time.Instant;
import java.util.UUID;

/**
 * The one body of "move this service to START/RESTART": authorize, find the definition and its machine, ask the
 * agent, then write the chain event - and never let a failed chain append hide the fact that the machine was
 * already asked.
 *
 * <p>The start and restart use cases differ only in the verb and the action they name. Two copies of this body
 * would have let one of them grow an audit gap handler the other did not have, which is the one difference an
 * operator must not discover from a chain with a hole in it.
 */
final class ServiceControl {

    private static final System.Logger LOG = System.getLogger("lightningpom.core.usecase");

    private ServiceControl() {}

    static void perform(
            Principal caller,
            TenantId tenant,
            UUID id,
            ServiceAction serviceAction,
            String verb,
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            Instant now) {
        ServiceDefinition definition =
                definitions.find(tenant, id).orElseThrow(() -> new ServiceNotFoundException("no such service"));
        AgentRecord agent = agents.findById(tenant, new AgentId(definition.agentId()))
                .orElseThrow(() -> new ServiceNotFoundException("no such service"));
        gateway.control(agent, id.toString(), serviceAction);
        String detail = AuditDetails.of("name", definition.name(), "state", "RUNNING");
        try {
            unitOfWork.run(() ->
                    audit.append(AuditEvent.of(tenant, caller.id(), verb, AuditTargets.SERVICE + id, detail, now)));
        } catch (RuntimeException rolledBack) {
            auditGaps.record();
            LOG.log(
                    System.Logger.Level.ERROR,
                    "AUDIT_GAP action=" + verb + " serviceId=" + id + " tenant=" + tenant
                            + " cause=" + rolledBack.getClass().getSimpleName()
                            + " chainCheckCannotDetect=true");
        }
    }
}
