package com.lightningpom.core.port;

/**
 * The machine refused to run the command, and said why.
 *
 * <p>It is a refusal and not a failure: the machine answered, and the answer is that its own policy would not
 * run this. A {@link CommandTimedOutException} says the machine went quiet; a
 * {@link CommandResultLostException} says the machine answered for a command that had already been accounted
 * for. Neither is this, and an operator reading one of them would look for a transport problem that is not
 * there.
 */
public class CommandRefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;
    private final String field;

    public CommandRefusedException(String commandId, String code, String field, String reason) {
        super("command " + commandId + " was refused by the agent (" + code + "): " + reason);
        this.code = code;
        this.field = field == null ? "" : field;
    }

    /** The machine-readable reason, for the run row and the operator's console. */
    public String code() {
        return code;
    }

    /** Which part of the request was refused, so the operator knows what to change. */
    public String field() {
        return field;
    }
}
