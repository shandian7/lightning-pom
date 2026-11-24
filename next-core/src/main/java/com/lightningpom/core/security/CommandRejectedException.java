package com.lightningpom.core.security;

/**
 * A command was refused by the deployment's defence-in-depth deny policy before it reached the machine
 * (P2#15). Distinct from an authorization failure: RBAC already passed - this is the optional speed bump
 * against a dangerous literal argv, and the refusal is recorded as a `command.rejected` audit event.
 */
public class CommandRejectedException extends RuntimeException {

    private final String reason;

    public CommandRejectedException(String reason) {
        super("the command was refused by the deployment policy: " + reason);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
