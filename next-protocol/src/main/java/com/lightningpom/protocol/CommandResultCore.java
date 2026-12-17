package com.lightningpom.protocol;

/** Core command result fields: command id, exit status, digests and truncation flags. */
public record CommandResultCore(
        String commandId,
        Integer exitCode,
        OpaqueBytes stdoutSha256,
        int stdoutBytes,
        OpaqueBytes stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean timedOut,
        boolean outputIncomplete) {}
