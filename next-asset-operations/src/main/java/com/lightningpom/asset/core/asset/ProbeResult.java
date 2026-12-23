package com.lightningpom.asset.core.asset;

import com.lightningpom.core.asset.Asset;

/** The fingerprint a host presented, in the store's {@code SHA-256:} form. */
public record ProbeResult(String hostKeyFingerprint) {

    public ProbeResult {
        if (hostKeyFingerprint == null || !hostKeyFingerprint.startsWith(Asset.FINGERPRINT_PREFIX)) {
            throw new IllegalArgumentException(
                    "a probe result must carry a " + Asset.FINGERPRINT_PREFIX + " fingerprint");
        }
    }
}
