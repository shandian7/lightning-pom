package com.lightningpom.core.docker;

import com.lightningpom.core.asset.SealedSecret;

/**
 * Seals and opens registry credentials. The port hides the key and the envelope format from the use
 * cases; a row never holds anything this implementation did not produce.
 */
public interface DockerRegistryCipher {

    SealedSecret seal(DockerRegistryCredentials credentials);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    DockerRegistryCredentials open(SealedSecret sealed);
}
