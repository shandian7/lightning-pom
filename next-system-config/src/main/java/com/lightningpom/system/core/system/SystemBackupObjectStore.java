package com.lightningpom.system.core.system;

import java.util.NoSuchElementException;

/** The offsite object store a backup can be mirrored to. Implementations must be idempotent per key. */
public interface SystemBackupObjectStore {

    void put(String key, byte[] bytes);

    /** @throws NoSuchElementException when the key is absent */
    byte[] get(String key);

    void delete(String key);
}
