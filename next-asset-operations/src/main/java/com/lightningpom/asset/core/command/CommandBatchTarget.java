package com.lightningpom.asset.core.command;

import com.lightningpom.core.AgentId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One machine's place in a batch. {@code runId} is null until the dispatcher links the run it created; the
 * link and the run row are written in one transaction so a target never points at a run that does not exist,
 * and a run is never created without its target knowing. {@code error} is set when dispatch was refused.
 */
public record CommandBatchTarget(UUID batchId, AgentId agent, UUID runId, String error, Instant createdAt) {

    /** The same ceiling the dispatch refusal text is bounded to, one place rather than two copies. */
    public static final int MAX_ERROR_CHARS = 256;

    public CommandBatchTarget {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(createdAt, "createdAt");
        if (error != null && error.length() > MAX_ERROR_CHARS) {
            throw new IllegalArgumentException("error must be at most " + MAX_ERROR_CHARS + " chars");
        }
    }

    public static CommandBatchTarget pending(UUID batchId, AgentId agent, Instant createdAt) {
        return new CommandBatchTarget(batchId, agent, null, null, createdAt);
    }

    /** Bounds a refusal message to the column width; a null message reads as a generic refusal. */
    public static String boundedError(String message) {
        String text = message == null ? "dispatch refused" : message;
        return text.length() <= MAX_ERROR_CHARS ? text : text.substring(0, MAX_ERROR_CHARS);
    }
}
