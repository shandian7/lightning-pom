package com.lightningpom.core.command;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One asynchronous run of a command or a script. The row is the record; the digest and byte count are the
 * command channel's summary, not the output text.
 *
 * <p>{@code scriptId} is null for a raw command dispatch. {@code commandId} is the id the abort and running
 * mirror already understand. {@code failureReason} is only set on {@link CommandRunStatus#FAILED}, and the
 * terminal row always carries {@code finishedAt}.
 */
public record CommandRun(
        UUID id,
        TenantId tenant,
        AgentId agent,
        String actor,
        String commandId,
        UUID scriptId,
        CommandRunStatus status,
        String failureReason,
        Integer exitCode,
        String stdoutSha256,
        int stdoutBytes,
        String stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean outputIncomplete,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        boolean environmentDropped) {

    /** A non-zero exit is the only failure that carries an exit code; the other reasons are transport facts. */
    public static final String EXIT_CODE = "EXIT_CODE";

    /** The heartbeat said the machine is no longer running it, and no result arrived. */
    public static final String RESULT_LOST = "RESULT_LOST";

    /** No live session, or the machine was revoked between the row and the dispatch. */
    public static final String AGENT_UNREACHABLE = "AGENT_UNREACHABLE";

    /** Any other runtime failure on the dispatch path. */
    public static final String ERROR = "ERROR";

    /**
     * The machine refused to run the command, and said why. The reason follows the prefix, so a reader can
     * tell "the machine would not run this" from "the machine could not be reached" without parsing prose.
     */
    public static final String POLICY_REFUSED = "POLICY_REFUSED:";

    /** The machine never advertised {@code exec.policy}, so the control plane refused to send a V2 frame. */
    public static final String AGENT_POLICY_UNSUPPORTED = "AGENT_POLICY_UNSUPPORTED";

    /** The shape every caller that does not track the environment entitlement keeps. */
    public CommandRun(
            UUID id,
            TenantId tenant,
            AgentId agent,
            String actor,
            String commandId,
            UUID scriptId,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt) {
        this(
                id,
                tenant,
                agent,
                actor,
                commandId,
                scriptId,
                status,
                failureReason,
                exitCode,
                stdoutSha256,
                stdoutBytes,
                stderrSha256,
                stderrBytes,
                truncated,
                outputIncomplete,
                createdAt,
                startedAt,
                finishedAt,
                false);
    }

    public CommandRun {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        if (status.isTerminal() && finishedAt == null) {
            throw new IllegalArgumentException("a terminal run needs finishedAt");
        }
        if (!status.isTerminal() && finishedAt != null) {
            throw new IllegalArgumentException("a non-terminal run cannot have finishedAt");
        }
        if ((status == CommandRunStatus.SUCCEEDED
                        || status == CommandRunStatus.ABORTED
                        || status == CommandRunStatus.TIMED_OUT)
                && failureReason != null) {
            throw new IllegalArgumentException(status + " does not carry a failure reason");
        }
        if (status == CommandRunStatus.FAILED && (failureReason == null || failureReason.isBlank())) {
            throw new IllegalArgumentException("a failed run needs a failure reason");
        }
    }

    /** The terminal event's sequence number, or 0 while the run is still in flight. */
    public long terminalSequence() {
        return finishedAt == null ? 0L : CommandRunEvent.TERMINAL_SEQUENCE;
    }
}
