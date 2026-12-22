package com.lightningpom.protocol;

/**
 * Repository credentials travelling with one build request.
 *
 * <p>The same shape {@link DockerPullAuth} established: the control plane opens them from the repository
 * row's envelope, they live for the length of one frame, and they never enter the audit chain. The runner
 * presents them to the system git through a temporary askpass helper or identity file - never in the URL,
 * never in an argument vector, never in a log line. {@code toString} is redacted so a log line that printed
 * the request cannot print the secret.
 *
 * <p>Exactly one secret: a password for the https transport, or a private key for the ssh transport. A row
 * carrying both was refused where it was recorded, and the frame refuses it again rather than trust the
 * sender to have checked.
 */
public record BuildAuth(String username, String password, String privateKey) {

    public BuildAuth {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("repository credentials need a username");
        }
        boolean hasPassword = password != null && !password.isEmpty();
        boolean hasKey = privateKey != null && !privateKey.isEmpty();
        if (!hasPassword && !hasKey) {
            throw new IllegalArgumentException("repository credentials need a password or a private key");
        }
        if (hasPassword && hasKey) {
            throw new IllegalArgumentException(
                    "repository credentials carry one secret: a password or a private key, not both");
        }
    }

    @Override
    public String toString() {
        return "BuildAuth[redacted, username=" + username + "]";
    }
}
