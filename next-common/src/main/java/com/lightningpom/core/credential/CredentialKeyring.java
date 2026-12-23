package com.lightningpom.core.credential;

import java.util.Map;
import java.util.Set;

/**
 * The key versions this deployment can open, plus the one active version new seals use.
 *
 * <p>A version is never removed from the ring while rows still name it: opening selects the key by the row's
 * {@code keyVersion}, so an old version is still needed until every row has been re-sealed. The active version
 * is the one {@code seal} uses; rotation moves it forward by exactly one after re-sealing the rows.
 */
public record CredentialKeyring(Map<Integer, byte[]> keys, int activeVersion) {

    public CredentialKeyring {
        if (keys == null || keys.isEmpty()) {
            throw new IllegalArgumentException("a keyring needs at least one key");
        }
        for (Map.Entry<Integer, byte[]> entry : keys.entrySet()) {
            if (entry.getKey() == null || entry.getKey() < 1) {
                throw new IllegalArgumentException("a key version is a positive integer");
            }
            byte[] key = entry.getValue();
            if (key == null || key.length != 32) {
                throw new IllegalArgumentException("key version " + entry.getKey() + " must be 32 bytes");
            }
        }
        if (!keys.containsKey(activeVersion)) {
            throw new IllegalArgumentException("the active key version " + activeVersion + " is not in the ring");
        }
        keys = Map.copyOf(keys);
    }

    /** The key new seals use. */
    public byte[] active() {
        return keys.get(activeVersion);
    }

    /** The key that opens a row sealed with {@code version}. */
    public byte[] key(int version) {
        byte[] key = keys.get(version);
        if (key == null) {
            throw new IllegalStateException("no credential key version " + version + " in this deployment's ring");
        }
        return key;
    }

    public Set<Integer> versions() {
        return keys.keySet();
    }
}
