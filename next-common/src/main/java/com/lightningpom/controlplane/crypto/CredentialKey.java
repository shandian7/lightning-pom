package com.lightningpom.controlplane.crypto;

/**
 * The one 32-byte key this deployment seals stored credentials with, resolved once at startup.
 *
 * <p>It exists so the asset cipher and the registry cipher cannot resolve two different keys: standalone
 * generates the key file on first boot, and two beans each resolving it would race exactly once, on the
 * deployment that has no key yet. {@code toString} prints nothing because a log line is not a key ring.
 */
public record CredentialKey(byte[] bytes) {

    public CredentialKey {
        if (bytes == null || bytes.length != 32) {
            throw new IllegalArgumentException("the credential key must be 32 bytes");
        }
    }

    @Override
    public String toString() {
        return "CredentialKey[redacted]";
    }
}
