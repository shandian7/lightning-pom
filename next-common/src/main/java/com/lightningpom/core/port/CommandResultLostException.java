package com.lightningpom.core.port;

/**
 * The agent reported it is no longer running this command, and no result frame for it ever arrived.
 *
 * <p>Kept distinct from {@link CommandTimedOutException} because the two say different things about the
 * machine: a timeout means nobody answered and the process may still be alive, while this one means the
 * machine answered about its own work and this command is not in it. What is lost is the outcome — exit
 * status and output counts are unrecoverable, so nothing here invents them.
 */
public class CommandResultLostException extends RuntimeException {

    public CommandResultLostException(String message) {
        super(message);
    }
}
