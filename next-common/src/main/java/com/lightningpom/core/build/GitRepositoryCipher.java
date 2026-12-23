package com.lightningpom.core.build;

import com.lightningpom.core.asset.SealedSecret;

/**
 * Seals and opens repository credentials. The port hides the key and the envelope format from the use
 * cases; a row never holds anything this implementation did not produce.
 */
public interface GitRepositoryCipher {

    SealedSecret seal(GitCredentials credentials);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    GitCredentials open(SealedSecret sealed);
}
