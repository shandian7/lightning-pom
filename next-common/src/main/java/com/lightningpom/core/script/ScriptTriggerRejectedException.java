package com.lightningpom.core.script;

/**
 * A public trigger call was refused before anything ran (M15-4).
 *
 * <p>Unknown, revoked and expired are one refusal on purpose: an unauthenticated caller must not be able to
 * sort tokens into "never existed", "closed on purpose" and "not valid any more". The distinction stays in
 * the log line the use case writes, never in the answer.
 */
public class ScriptTriggerRejectedException extends RuntimeException {

    public ScriptTriggerRejectedException(String message) {
        super(message);
    }
}
