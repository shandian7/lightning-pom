package com.lightningpom.asset.core.terminal;

/** No terminal slot is free for this account or tenant on this instance. */
public class TerminalCapacityException extends RuntimeException {

    public TerminalCapacityException(String message) {
        super(message);
    }
}
