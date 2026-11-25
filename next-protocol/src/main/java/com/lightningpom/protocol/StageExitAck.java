package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Confirms that the process tree named by a cancellation frame has stopped. The token, attempt and stage run
 * identify one request; a late acknowledgement from an older attempt must not close a newer stage run.
 */
public record StageExitAck(
        String runId,
        String stageRunId,
        int attempt,
        String ackToken,
        Integer exitCode,
        String signal,
        Long pid,
        boolean descendantsExited,
        StageExitResult result) {

    public StageExitAck {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(ackToken, "ackToken");
        Objects.requireNonNull(result, "result");
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be at least 1");
        }
        if (runId.isBlank() || stageRunId.isBlank() || ackToken.isBlank()) {
            throw new IllegalArgumentException("runId, stageRunId and ackToken must not be blank");
        }
        WireText.requireWellFormed(runId, "runId");
        WireText.requireWellFormed(stageRunId, "stageRunId");
        WireText.requireWellFormed(ackToken, "ackToken");
        if (signal != null) {
            WireText.requireWellFormed(signal, "signal");
        }
        if (pid != null && pid < 1) {
            throw new IllegalArgumentException("pid must be positive");
        }
    }
}
