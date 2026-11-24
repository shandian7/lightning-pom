package com.lightningpom.core.system;

/** The offsite object store a backup can be mirrored to. Implementations must be idempotent per key. */
public interface SystemBackupObjectStore {

    void put(String key, byte[] bytes);

    /** @throws java.util.NoSuchElementException when the key is absent */
    byte[] get(String key);

    void delete(String key);
}
