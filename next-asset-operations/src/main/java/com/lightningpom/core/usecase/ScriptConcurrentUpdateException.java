package com.lightningpom.core.usecase;

/** Another write landed between the read and this update; the caller has to read again and decide. */
public class ScriptConcurrentUpdateException extends RuntimeException {

    public ScriptConcurrentUpdateException(String message) {
        super(message);
    }
}
