package com.lightningpom.core.script;

/**
 * The trigger is valid but its minimum interval has not elapsed (M15-4).
 *
 * <p>This is a different answer from {@link ScriptTriggerRejectedException}: the caller holds a live
 * credential and may try again, so 429 with the interval is actionable where 401 would send them looking for a
 * new token. It is still rate limiting rather than a statement about the caller's rights.
 */
public class ScriptTriggerThrottledException extends RuntimeException {

    private final int minIntervalSeconds;

    public ScriptTriggerThrottledException(int minIntervalSeconds) {
        super("this trigger may run at most once every " + minIntervalSeconds + " seconds");
        this.minIntervalSeconds = minIntervalSeconds;
    }

    public int minIntervalSeconds() {
        return minIntervalSeconds;
    }
}
