package com.lightningpom.asset.core.command;

/** A batch id this tenant does not own. The controller translates it to the same 404 shape as every domain. */
public class CommandBatchNotFoundException extends RuntimeException {

    public CommandBatchNotFoundException(String message) {
        super(message);
    }
}
