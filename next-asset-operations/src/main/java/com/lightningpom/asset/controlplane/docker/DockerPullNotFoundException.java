package com.lightningpom.asset.controlplane.docker;

/** A pull id this instance is not holding for this tenant and agent. Answered as 404. */
public final class DockerPullNotFoundException extends RuntimeException {

    public DockerPullNotFoundException(String message) {
        super(message);
    }
}
