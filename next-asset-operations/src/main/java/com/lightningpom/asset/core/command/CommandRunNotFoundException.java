package com.lightningpom.asset.core.command;

/** No run with that id in this tenant, or the run belongs to another machine. */
public final class CommandRunNotFoundException extends RuntimeException {

    public CommandRunNotFoundException(String message) {
        super(message);
    }
}
