package com.lightningpom.core.command;

/** Stdout/stderr digests, byte counts, truncation and incompleteness flags of one command run. */
public record CommandRunOutput(
        String stdoutSha256,
        int stdoutBytes,
        String stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean outputIncomplete) {}
