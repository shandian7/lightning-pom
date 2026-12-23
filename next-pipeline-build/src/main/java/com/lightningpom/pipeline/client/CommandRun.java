package com.lightningpom.pipeline.client;

import com.lightningpom.core.command.CommandRunStatus;
import java.util.UUID;

/**
 * The command-run facts the pipeline service reads.
 *
 * <p>The command-run rows belong to the asset-operations service. A pipeline stage that dispatched a
 * command needs to know whether that command finished, what it exited with and how much it wrote - and
 * nothing else. The output text itself stays on the command channel's side of the boundary; the digests and
 * the byte counts are the summary of it.
 */
public record CommandRun(
        UUID id,
        String commandId,
        CommandRunStatus status,
        String failureReason,
        Integer exitCode,
        int stdoutBytes,
        int stderrBytes) {}
