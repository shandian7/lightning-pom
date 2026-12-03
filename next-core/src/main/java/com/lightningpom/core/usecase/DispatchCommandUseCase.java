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
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.CommandGuardPolicy;
import com.lightningpom.core.security.CommandRejectedException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.CommandDispatch;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.Optional;

/**
 * Runs one command on one agent and records that it happened.
 *
 * <p>The gateway call is deliberately outside the unit of work. Waiting on a socket while holding a
 * database connection turns a slow machine into pool exhaustion for the whole control plane; only
 * the bookkeeping afterwards is transactional. If that bookkeeping fails the command has still
 * really run, so the outcome is returned rather than hidden by rolling the result back.
 *
 * <p><b>The rollback is an audit gap, and the chain check cannot see it.</b> The event, the last-seen
 * write and the chain head all roll back together, so sequence numbers stay contiguous and every
 * integrity query still reports zero gaps. What remains is a structured WARN on this instance and one
 * tick of {@link AuditGapCounter}, which the operations page exposes so a monitor can alert on it.
 * A retry is deliberately not attempted: replaying a command to write its row would run it twice.
 */
public final class DispatchCommandUseCase {

    public static final String ACTION = "command.dispatch";
    /** A refusal is its own audit verb so the progress view can separate "ran" from "never sent". */
    public static final String REJECTED_ACTION = "command.rejected";

    private static final System.Logger LOG = System.getLogger(DispatchCommandUseCase.class.getName());

    private final AgentStore agents;
    private final CommandGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;
    private final CommandGuardPolicy guard;

    public DispatchCommandUseCase(
            AgentStore agents, CommandGateway gateway, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(agents, gateway, audit, unitOfWork, new AuditGapCounter(), CommandGuardPolicy.disabled());
    }

    public DispatchCommandUseCase(
            AgentStore agents,
            CommandGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this(agents, gateway, audit, unitOfWork, auditGaps, CommandGuardPolicy.disabled());
    }

    public DispatchCommandUseCase(
            AgentStore agents,
            CommandGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            CommandGuardPolicy guard) {
        this.agents = agents;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
        this.guard = guard;
    }

    public CommandResult dispatch(Principal caller, TenantId tenant, AgentId id, CommandDispatch command, Instant now) {
        return dispatch(caller, tenant, id, command, now, null);
    }

    /**
     * The same dispatch, with the audit row naming {@code auditSubject} instead of the argv.
     *
     * <p>For callers whose argv is assembled from a stored template plus credentials decrypted into this
     * call. Printing that argv would put those credentials on a chain readable by roles that may not
     * dispatch anything, so the row names the subject (a script id, say) and the outcome instead. The
     * gateway still receives the full command: only the audit text is redacted. Authorisation is asked
     * before the machine lookup, so a role that may not dispatch learns nothing about the fleet.
     */
    public CommandResult dispatch(
            Principal caller, TenantId tenant, AgentId id, CommandDispatch command, Instant now, String auditSubject) {
        return dispatch(caller, tenant, id, command, now, auditSubject, null);
    }

    public CommandResult dispatch(
            Principal caller,
            TenantId tenant,
            AgentId id,
            CommandDispatch command,
            Instant now,
            String auditSubject,
            CommandOutputSink outputSink) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.DISPATCH_COMMAND, ResourceType.AGENT, tenant, id.value(), null);

        // The lookup every machine-facing entry point shares: an unknown id and a revoked machine are
        // refused here with the words callers have always received, and the gateway is not touched. The
        // pair used to be spelled inline in eight use cases; keeping it here makes this the one place
        // that decides what "this machine is gone" means.
        AgentRecord agent = AgentScope.requireActive(agents, tenant, id);

        // The optional deny policy (P2#15) is a speed bump, not a boundary - RBAC and the row check above
        // already passed. A hit never reaches the machine and is recorded with the reason, so a fat-fingered
        // `mkfs` shows up as a refused event rather than a silent no-op or a successful dispatch.
        Optional<String> refusal = guard.refusal(command.argv());
        if (refusal.isPresent()) {
            recordRefusal(tenant, caller, id, command, auditSubject, refusal.get(), now);
            throw new CommandRejectedException(refusal.get());
        }

        CommandResult result;
        try {
            result = gateway.dispatch(agent, command);
        } catch (CommandRefusedException refused) {
            // The machine refused it, which is a decision and not a gap: nothing ran, so there is no
            // "executed but not recorded" to fear. The audit says so with the code the machine gave.
            recordRefusal(tenant, caller, id, command, auditSubject, refused.code(), now);
            throw refused;
        }
        if (outputSink != null) {
            try {
                for (var output : result.outputs()) {
                    outputSink.accept(output);
                }
                outputSink.completed(result);
            } catch (RuntimeException outputFailed) {
                LOG.log(
                        System.Logger.Level.ERROR,
                        "AUDIT_GAP action=command.output commandId=" + command.commandId() + " agentId=" + id
                                + " cause=" + outputFailed.getClass().getSimpleName(),
                        outputFailed);
            }
        }

        recordOutcome(tenant, caller, id, command.commandId(), result, describe(command, result, auditSubject), now);
        return result;
    }

    /**
     * The bookkeeping after a command really ran. One catch for both dispatch shapes: a second copy would be a
     * second place to forget the gap counter, and it would move the module past its visible-catch ceiling.
     */
    private void recordOutcome(
            TenantId tenant,
            Principal caller,
            AgentId id,
            String commandId,
            CommandResult result,
            String detail,
            Instant now) {
        String checkedDetail = AuditDetails.checked(detail);
        try {
            unitOfWork.run(() -> {
                agents.markSeen(tenant, id, now);
                audit.append(AuditEvent.of(tenant, caller.id(), ACTION, AuditTargets.AGENT + id, checkedDetail, now));
                return null;
            });
        } catch (RuntimeException rolledBack) {
            // Structured, bounded, and free of the argv: this line is the only evidence the loss happened.
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + ACTION + " commandId=" + commandId + " agentId=" + id + " tenant=" + tenant,
                    rolledBack);
        }
    }

    /**
     * The V2 path: the same authorization and audit as the legacy dispatch, but the working directory is a root
     * id the agent resolves locally. The capability gate lives in the gateway - here the only extra decision
     * is the deny policy, which sees the same argv and cannot be bypassed by changing the frame shape.
     */
    public CommandResult dispatchV2(
            Principal caller,
            TenantId tenant,
            AgentId id,
            com.lightningpom.protocol.CommandExecutionSpec spec,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.DISPATCH_COMMAND, ResourceType.AGENT, tenant, id.value(), null);

        AgentRecord agent = AgentScope.requireActive(agents, tenant, id);

        Optional<String> refusal = guard.refusal(spec.argv());
        if (refusal.isPresent()) {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(
                        tenant,
                        caller.id(),
                        REJECTED_ACTION,
                        AuditTargets.AGENT + id,
                        AuditDetails.checked("commandId=" + spec.commandId() + " reason=" + refusal.get()),
                        now));
                return null;
            });
            throw new CommandRejectedException(refusal.get());
        }

        CommandResult result;
        try {
            result = gateway.dispatchV2(agent, spec);
        } catch (CommandRefusedException refused) {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(
                        tenant,
                        caller.id(),
                        REJECTED_ACTION,
                        AuditTargets.AGENT + id,
                        AuditDetails.checked("commandId=" + spec.commandId() + " reason=" + refused.code()),
                        now));
                return null;
            });
            throw refused;
        }

        recordOutcome(
                tenant,
                caller,
                id,
                spec.commandId(),
                result,
                AuditDetails.checked("commandId=" + spec.commandId()
                        + " exit=" + result.exitCode()
                        + " cwd=" + spec.rootId() + "/" + spec.relativePath()
                        + " envNames=" + names(result.envNames(), spec.environment())
                        + " envDigest=" + orUnknown(result.envSha256())
                        + " policy=" + orUnknown(result.policyId(), spec.policyId())
                        + " decision=" + decision(result)),
                now);
        return result;
    }

    /** Writes the refusal on its own; unlike a dispatched command nothing ran, so there is no gap to fear. */
    private void recordRefusal(
            TenantId tenant,
            Principal caller,
            AgentId id,
            CommandDispatch command,
            String auditSubject,
            String reason,
            Instant now) {
        String detail = "commandId=" + command.commandId()
                + " reason=" + reason
                + " cwd=" + orUnknown(command.workingDirectory())
                + " envNames=" + names(null, command.environment())
                + " policy=" + "legacy/1"
                + " decision=refuse:" + reason
                + (auditSubject == null ? " argv=" + command.argv() : " argvRedacted=" + auditSubject);
        // No AUDIT_GAP catch here on purpose: a refused command never ran, so there is no "executed but
        // unaudited" window to worry about. If the row cannot be written the refusal propagates and the
        // command run is marked failed by the caller - which is honest, unlike recording a gap for an
        // operation that never reached the machine.
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(
                    tenant, caller.id(), REJECTED_ACTION, AuditTargets.AGENT + id, AuditDetails.checked(detail), now));
            return null;
        });
    }

    private static String describe(CommandDispatch command, CommandResult result, String auditSubject) {
        String detail = "commandId=" + command.commandId()
                + " exit=" + result.exitCode()
                + " stdoutBytes=" + result.stdoutBytes()
                + " stderrBytes=" + result.stderrBytes()
                + " truncated=" + result.truncated()
                + " outputIncomplete=" + result.outputIncomplete()
                + " timedOut=" + result.timedOut()
                + " cwd=" + orUnknown(command.workingDirectory())
                + " envNames=" + names(result.envNames(), command.environment())
                + " envDigest=" + orUnknown(result.envSha256())
                + " policy=" + orUnknown(result.policyId(), "legacy/1")
                + " decision=" + decision(result)
                + (auditSubject == null ? " argv=" + command.argv() : " argvRedacted=" + auditSubject);
        return AuditDetails.checked(detail);
    }

    /** Names only: a value is the part a peer controls and the part an audit must not keep. */
    private static String names(java.util.List<String> proven, java.util.Map<String, String> requested) {
        java.util.List<String> names = proven == null || proven.isEmpty()
                ? (requested == null
                        ? java.util.List.of()
                        : requested.keySet().stream().sorted().toList())
                : proven;
        return names.toString();
    }

    private static String decision(CommandResult result) {
        return result.refusalCode() == null ? "allow" : "would-refuse:" + result.refusalCode();
    }

    private static String orUnknown(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }

    private static String orUnknown(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
