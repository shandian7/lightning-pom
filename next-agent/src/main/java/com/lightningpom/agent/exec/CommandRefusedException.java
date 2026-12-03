package com.lightningpom.agent.exec;

/**
 * A command the local execution policy refused before anything was spawned.
 *
 * <p>The refusal is a terminal state with a machine-readable reason, not a log line and not a timeout. A
 * refusal that arrives as a timeout tells the operator "the machine is stuck"; a refusal that arrives as a
 * failure tells them "the binary is missing"; only a refusal that names itself tells them "this machine's
 * policy would not run that", which is the only one of the three they can act on.
 *
 * <p>The codes are the {@code EXEC_*} family. They are appended to the shared wire error codes rather than
 * invented here, so the control plane and the agent read the same vocabulary.
 */
public final class CommandRefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;
    private final String field;

    public CommandRefusedException(String code, String field, String message) {
        super(message);
        this.code = code;
        this.field = field;
    }

    /** The refusal's reason, for the operator: {@code EXEC_PATH_ESCAPE} and the like. */
    public String code() {
        return code;
    }

    /** Which part of the request was refused, so the operator knows what to change. */
    public String field() {
        return field;
    }
}
