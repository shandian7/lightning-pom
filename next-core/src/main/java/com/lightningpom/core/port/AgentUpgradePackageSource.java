package com.lightningpom.core.port;

import com.lightningpom.protocol.AgentUpgradeOffer;

/** The configured signed package: bytes, detached signature, and the trust anchor used to verify both. */
public interface AgentUpgradePackageSource {

    /** The version this package carries - the channel's newest agent release, never a caller's string. */
    String version();

    byte[] bytes() throws Exception;

    byte[] signature() throws Exception;

    String packageName();

    String sha256Hex(byte[] bytes);

    String minVersion();

    boolean verify(byte[] bytes, byte[] signature) throws Exception;

    int compareVersions(String left, String right);

    AgentUpgradeOffer offer(String upgradeId, String transferId, String toVersion, byte[] bytes, byte[] signature);
}
