package com.lightningpom.core.script;

/**
 * A stored script that cannot be turned into one command: a malformed placeholder, a placeholder nobody
 * supplied a value for, an ambiguous name, or a value that cannot be an argument.
 *
 * <p>Extends {@link IllegalArgumentException} on purpose: the HTTP boundary already answers that family with
 * 400 and the message, which is what a caller needs — the sentence names the placeholder they forgot.
 */
public class ScriptTemplateException extends IllegalArgumentException {

    public ScriptTemplateException(String message) {
        super(message);
    }
}
