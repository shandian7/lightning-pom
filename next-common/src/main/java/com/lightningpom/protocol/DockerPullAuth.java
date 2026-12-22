package com.lightningpom.protocol;

/**
 * Registry credentials travelling with one pull request.
 *
 * <p>This record crosses the session because the engine on the customer's machine is the only party that
 * can present them. They are opened from the registry row on the control plane, live for the length of one
 * frame, and never enter the audit chain; {@code toString} is redacted so a log line that printed the
 * request cannot print the secret.
 */
public record DockerPullAuth(String username, String secret) {

    public DockerPullAuth {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("registry credentials need a username");
        }
        if (secret == null || secret.isEmpty()) {
            throw new IllegalArgumentException("registry credentials need a secret");
        }
    }

    @Override
    public String toString() {
        return "DockerPullAuth[redacted, username=" + username + "]";
    }
}
