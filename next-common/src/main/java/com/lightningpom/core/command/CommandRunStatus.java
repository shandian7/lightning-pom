package com.lightningpom.core.command;

/**
 * Where one asynchronous command or script run stands.
 *
 * <p>Six states, four of them terminal. {@code QUEUED} is the row the control plane writes before the machine
 * is asked; {@code RUNNING} is written when the dispatch leaves this instance. {@code TIMED_OUT} is a terminal
 * state rather than an HTTP 504 because the request no longer holds the wait: the machine may still be running,
 * but the platform's answer is "no result inside the deadline". {@code ABORTED} is the operator's stop, and
 * {@code FAILED} carries a reason when the command exited non-zero, the outcome was lost, or the machine could
 * not be reached.
 */
public enum CommandRunStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    ABORTED,
    TIMED_OUT;

    /** Whether this is an end state. A terminal row is evidence, not a cursor. */
    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == ABORTED || this == TIMED_OUT;
    }
}
