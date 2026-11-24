package com.lightningpom.core.asset;

/**
 * Seals and opens asset credentials. The port hides the key material and the envelope format from the
 * use cases; a store row never holds anything this implementation did not produce.
 */
public interface AssetSecretCipher {

    SealedSecret seal(AssetCredentials credentials);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    AssetCredentials open(SealedSecret sealed);
}
