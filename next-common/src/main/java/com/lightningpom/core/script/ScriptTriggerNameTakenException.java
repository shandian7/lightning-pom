package com.lightningpom.core.script;

/** This script already has a trigger under that name; the unique index is what states it, this is the sentence. */
public class ScriptTriggerNameTakenException extends RuntimeException {

    public ScriptTriggerNameTakenException(String message) {
        super(message);
    }
}
