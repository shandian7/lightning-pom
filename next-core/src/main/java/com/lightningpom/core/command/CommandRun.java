package com.lightningpom.core.command;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One asynchronous run of a command or a script. The row is the record; the digest and byte count are the
 * command channel's summary, not the output text.
 *
 * <p>{@code scriptId} is null for a raw command dispatch. {@code commandId} is the id the abort and running
 * mirror already understand. {@code failureReason} is only set on {@link CommandRunStatus#FAILED}, and the
 * terminal row always carries {@code finishedAt}.
 *
 * <p>The trailing seven fields are the execution proof the machine reported: which rulebook decided, which
 * root and relative directory were actually used, the names and digest of the environment the child saw,
 * and for a refused command the code and field it named. They are nullable because a run written before
 * the machine could report them (or before this column existed) answers "no proof", not "a clean run" -
 * and {@code environmentDropped} is not evidence of what happened, only that the overlay never applied.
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
        boolean environmentDropped,
        String policyId,
        String cwdRootId,
        String cwdRelative,
        List<String> envNames,
        String envSha256,
        String refusalCode,
        String refusalField) {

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
                false,
                null,
                null,
                null,
                List.of(),
                null,
                null,
                null);
    }

    /**
     * A row the dispatch path writes, still carrying {@code environmentDropped} but no execution proof: the
     * machine has not answered yet when the row is created, so what it will say is not known here.
     */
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
            Instant finishedAt,
            boolean environmentDropped) {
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
                environmentDropped,
                null,
                null,
                null,
                List.of(),
                null,
                null,
                null);
    }

    public CommandRun {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        envNames = envNames == null
                ? List.of()
                : envNames.stream().filter(Objects::nonNull).distinct().sorted().toList();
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
