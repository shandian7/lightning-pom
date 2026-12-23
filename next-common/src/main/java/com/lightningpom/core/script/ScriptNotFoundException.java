package com.lightningpom.core.script;

/** No script under that id in this tenant. Another tenant's id and a missing one look the same. */
public class ScriptNotFoundException extends RuntimeException {

    public ScriptNotFoundException(String message) {
        super(message);
    }
}
