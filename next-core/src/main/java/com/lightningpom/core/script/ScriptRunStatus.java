package com.lightningpom.core.script;

/**
 * How a script run ended, as the one field an operator filters the history by.
 *
 * <p>The command's own result already carries an exit code and a timeout flag, so this is not a second
 * source of truth: it is the classification of those two facts into the four answers a person actually
 * asks for. {@code ABORTED} and {@code TIMED_OUT} both have a null exit code - the process did not exit,
 * it was stopped or killed - and are kept apart because "somebody stopped it" and "it ran too long" send
 * an operator to different places.
 */
public enum ScriptRunStatus {

    /** The process exited with code 0. */
    COMPLETED,

    /** The process exited with a non-zero code. */
    FAILED,

    /** A command nobody's process reported an exit for: it was stopped. */
    ABORTED,

    /** The command was still running at its deadline and was killed. */
    TIMED_OUT
}
