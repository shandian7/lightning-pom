package com.lightningpom.core.asset;

/**
 * A credential after encryption: the bytes that go to the store, plus the key version that can open
 * them. {@code toString} is redacted because this record travels inside {@link Asset}, and a record's
 * generated toString would otherwise put the ciphertext into any log line that printed the asset.
 */
public record SealedSecret(String ciphertext, int keyVersion) {

    public SealedSecret {
        if (ciphertext == null || ciphertext.isBlank()) {
            throw new IllegalArgumentException("a sealed secret needs ciphertext");
        }
        if (keyVersion < 1) {
            throw new IllegalArgumentException("a sealed secret needs a key version of at least 1");
        }
    }

    @Override
    public String toString() {
        return "SealedSecret[redacted, keyVersion=" + keyVersion + "]";
    }
}
