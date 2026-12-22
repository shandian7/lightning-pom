package com.lightningpom.core.docker;

/** A registry id or host the caller's tenant does not have. */
public final class DockerRegistryNotFoundException extends RuntimeException {

    public DockerRegistryNotFoundException(String message) {
        super(message);
    }
}
