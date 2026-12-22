package com.lightningpom.core.docker;

/**
 * What a registry row opens to: a username and the secret the engine presents. The record exists so the
 * secret has one shape on its way from the sealed column to the pull frame, and so a log line that printed
 * it cannot print the secret.
 */
public record DockerRegistryCredentials(String username, String secret) {

    /** The same ceilings the git credentials keep; see the reasoning there. */
    public static final int MAX_USERNAME_CHARS = 128;

    public static final int MAX_SECRET_CHARS = 4_096;

    public DockerRegistryCredentials {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("registry credentials need a username");
        }
        if (username.length() > MAX_USERNAME_CHARS) {
            throw new IllegalArgumentException(
                    "a registry username is at most " + MAX_USERNAME_CHARS + " characters, got " + username.length());
        }
        if (secret == null || secret.isEmpty()) {
            throw new IllegalArgumentException("registry credentials need a secret");
        }
        if (secret.length() > MAX_SECRET_CHARS) {
            throw new IllegalArgumentException(
                    "a registry secret is at most " + MAX_SECRET_CHARS + " characters, got " + secret.length());
        }
    }

    @Override
    public String toString() {
        return "DockerRegistryCredentials[redacted, username=" + username + "]";
    }
}
