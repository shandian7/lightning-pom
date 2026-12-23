package com.lightningpom.asset.core.script;

/** A tenant already has a script under that name; names are the operator's handle, not a comment. */
public class ScriptNameTakenException extends RuntimeException {

    public ScriptNameTakenException(String message) {
        super(message);
    }
}
