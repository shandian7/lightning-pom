package com.lightningpom.system.core.system;

import java.util.Base64;

/** The independent key that seals certificate material at rest; blank means the feature is unavailable. */
public record SystemCertificateKey(byte[] bytes) {

    public SystemCertificateKey {
        if (bytes == null || bytes.length != 32) {
            throw new IllegalArgumentException("the certificate key must be 32 bytes");
        }
        bytes = bytes.clone();
    }

    public static SystemCertificateKey fromBase64(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return new SystemCertificateKey(Base64.getDecoder().decode(text.trim()));
    }
}
