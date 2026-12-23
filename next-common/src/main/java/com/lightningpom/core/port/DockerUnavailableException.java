package com.lightningpom.core.port;

/**
 * No Docker engine answered on this machine.
 *
 * <p>The message is deliberately generic, and callers log it without the cause. {@code DOCKER_HOST} may
 * carry a registry-style credential in its user-info part, and an agent log is a file operators share;
 * the exception's cause is kept for tests and for a debugger, not for the log line.
 */
public class DockerUnavailableException extends RuntimeException {

    public DockerUnavailableException(String reason, Throwable cause) {
        super(reason, cause);
    }
}
