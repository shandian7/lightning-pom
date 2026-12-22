package com.lightningpom.core.port;

import com.lightningpom.core.system.PackageCompatibility;
import com.lightningpom.protocol.AgentUpgradeOffer;
import java.util.Optional;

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

    /**
     * What the package itself says about the peers and machines it can live with, read out of the signed
     * bytes rather than out of anyone's metadata. Empty when the package carries no declaration.
     */
    default Optional<PackageCompatibility> compatibility() {
        return Optional.empty();
    }

    AgentUpgradeOffer offer(String upgradeId, String transferId, String toVersion, byte[] bytes, byte[] signature);
}
