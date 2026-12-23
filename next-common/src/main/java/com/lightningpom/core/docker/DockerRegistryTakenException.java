package com.lightningpom.core.docker;

/** A tenant recorded the same registry host twice. Answered as 409; the host is the handle. */
public final class DockerRegistryTakenException extends RuntimeException {

    public DockerRegistryTakenException(String message) {
        super(message);
    }
}
