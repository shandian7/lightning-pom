package com.lightningpom.protocol;

/** The runner's answer to a correlated cancellation request. */
public enum StageExitResult {
    EXITED,
    ALREADY_EXITED,
    NOT_FOUND,
    UNREACHABLE,
    TIMEOUT
}
