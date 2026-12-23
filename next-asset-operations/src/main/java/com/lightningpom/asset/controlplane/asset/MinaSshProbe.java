package com.lightningpom.asset.controlplane.asset;

import com.lightningpom.asset.core.asset.ProbeResult;
import com.lightningpom.asset.core.asset.SshProbe;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;

/** The production probe: one authenticated connection, then close. The SSH work lives in MinaSshConnection. */
public final class MinaSshProbe implements SshProbe {

    @Override
    public ProbeResult probe(Asset asset, AssetCredentials credentials) {
        try (MinaSshConnection connection = MinaSshConnection.open(asset, credentials)) {
            return new ProbeResult(connection.hostKeyFingerprint());
        }
    }
}
