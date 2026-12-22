package com.lightningpom.system.core.system;

import java.util.Base64;

/** The independent 32-byte key that opens backup archives; blank means the feature is not configured. */
public record SystemBackupKey(byte[] bytes) {

    public SystemBackupKey {
        if (bytes == null || bytes.length != 32) {
            throw new IllegalArgumentException("the backup key must be 32 bytes");
        }
        bytes = bytes.clone();
    }

    public static SystemBackupKey fromBase64(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return new SystemBackupKey(Base64.getDecoder().decode(text.trim()));
    }
}
