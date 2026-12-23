package com.lightningpom.core.port;

/**
 * The agent did not answer within the allowed window. Kept distinct from an unreachable agent
 * because the command may still be running on the machine: the outcome is unknown, not absent.
 */
public class CommandTimedOutException extends RuntimeException {

    public CommandTimedOutException(String message) {
        super(message);
    }
}
