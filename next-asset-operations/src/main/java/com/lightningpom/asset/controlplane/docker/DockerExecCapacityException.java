package com.lightningpom.asset.controlplane.docker;

/**
 * The exec registry has no room for another running session: the platform's own ceiling is reached, not a
 * fault in the request. The handler answers it as 429 with {@code Retry-After}, because "wait for one to
 * finish" is advice a client can act on - the same shape the terminal's capacity exception keeps.
 */
public final class DockerExecCapacityException extends RuntimeException {

    public DockerExecCapacityException(String message) {
        super(message);
    }
}
