package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Stops one run the operator no longer waits for.
 *
 * <p>Cancelling a terminal run is not an error: the answer the operator wanted is already true, and a second
 * "stop" that failed would make a caller retry a fact. A cancel whose frame cannot reach the machine ends the
 * run as {@code RUNNER_LOST} instead of pretending it was stopped - the session that would have carried the
 * stop is gone, which is the same reason the runner's own end never arrives.
 *
 * <p>The audit event names the run; the operator's own reason is deliberately not a field, because the chain
 * has no vocabulary for free text and "cancelled" is the fact.
 */
public final class CancelBuildRunUseCase {

    private static final System.Logger LOG = System.getLogger(CancelBuildRunUseCase.class.getName());

    public static final Action ACTION = Action.MANAGE_BUILDS;

    public static final String VERB = "build.cancel";

    private final BuildRunStore runs;
    private final BuildConfigStore configs;
    private final BuildGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public CancelBuildRunUseCase(
            BuildRunStore runs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this(runs, null, gateway, audit, unitOfWork, auditGaps);
    }

    public CancelBuildRunUseCase(
            BuildRunStore runs,
            BuildConfigStore configs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.runs = runs;
        this.configs = configs;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    public BuildRun cancel(Principal caller, TenantId tenant, UUID configId, UUID runId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildRun run = BuildRunScope.require(caller, tenant, configId, runId, runs, configs, ACTION);
        if (run.isTerminal()) {
            return run;
        }
        try {
            gateway.cancel(run.runnerId(), runId.toString());
        } catch (AgentUnreachableException e) {
            runs.finish(tenant, runId, BuildRunStatus.FAILED, null, BuildRun.RUNNER_LOST, null, false, now);
            return runs.find(tenant, runId).orElse(run);
        }
        runs.finish(tenant, runId, BuildRunStatus.CANCELLED, null, null, null, false, now);
        String detail = AuditDetails.of("runId", runId.toString(), "status", BuildRunStatus.CANCELLED.name());
        try {
            unitOfWork.run(() ->
                    audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.RUN + runId, detail, now)));
        } catch (RuntimeException rolledBack) {
            // The stop was already sent; the lost row is the same gap DispatchCommandUseCase counts.
            auditGaps.record();
            LOG.log(
                    System.Logger.Level.ERROR,
                    "AUDIT_GAP action=" + VERB + " runId=" + runId + " tenant=" + tenant + " cause="
                            + rolledBack.getClass().getSimpleName() + " chainCheckCannotDetect=true");
        }
        return runs.find(tenant, runId).orElse(run);
    }
}
