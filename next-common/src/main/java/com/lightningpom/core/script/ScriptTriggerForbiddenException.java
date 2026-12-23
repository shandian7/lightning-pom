package com.lightningpom.core.script;

/**
 * A valid trigger whose owner may no longer run scripts, or whose tenant is suspended (M15-4).
 *
 * <p>It is a 403 like any other authorization refusal, but it is its own type so the answer can name the
 * trigger's owner in the third person instead of quoting a user id: the caller on this door is anonymous, and
 * the one fact it must not learn is which account the row belongs to.
 */
public class ScriptTriggerForbiddenException extends RuntimeException {

    public static final String OWNER_REVOKED = "the operator who created this trigger may no longer run scripts";

    public ScriptTriggerForbiddenException() {
        this(OWNER_REVOKED);
    }

    public ScriptTriggerForbiddenException(String message) {
        super(message);
    }
}
