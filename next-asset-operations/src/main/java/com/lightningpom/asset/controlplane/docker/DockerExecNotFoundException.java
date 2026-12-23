package com.lightningpom.asset.controlplane.docker;

/**
 * An exec session this instance is not holding for this tenant, machine and container. Answered as 404 so a
 * caller cannot tell "never existed" from "belongs to somebody else".
 */
public final class DockerExecNotFoundException extends RuntimeException {

    public DockerExecNotFoundException(String message) {
        super(message);
    }
}
