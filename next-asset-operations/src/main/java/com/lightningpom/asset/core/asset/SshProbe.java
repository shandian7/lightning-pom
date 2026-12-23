package com.lightningpom.asset.core.asset;

import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;

/**
 * Opens a connection to an asset and authenticates, without starting a shell.
 *
 * <p>Kept as a port so the use cases and the API can be tested without a host; the production adapter
 * is also where the host key is checked, because the check has to happen before a password or a key
 * is offered to the other side.
 */
public interface SshProbe {

    /**
     * @param asset       the target and the fingerprint to require; {@code null} fingerprint means first contact
     * @param credentials the opened secret
     * @return the fingerprint the host presented
     * @throws AssetUnreachableException when no connection can be established
     * @throws SshAuthFailedException    when the host refuses the credentials
     * @throws HostKeyChangedException   when a pinned fingerprint no longer matches
     * @throws InvalidKeyMaterialException when the stored key cannot be read
     */
    ProbeResult probe(Asset asset, AssetCredentials credentials);
}
