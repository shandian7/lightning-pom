package com.lightningpom.core.script;

/** No trigger under that id for this script in this tenant. Another tenant's id looks the same as a missing one. */
public class ScriptTriggerNotFoundException extends RuntimeException {

    public ScriptTriggerNotFoundException(String message) {
        super(message);
    }
}
