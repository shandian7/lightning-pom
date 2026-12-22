package com.lightningpom.core.build;

import com.lightningpom.core.asset.SealedSecret;

/**
 * Seals and opens the webhook secret. The port hides the key and the envelope format from the use cases and
 * from the receiving route: a row never holds anything this implementation did not produce.
 */
public interface BuildHookCipher {

    SealedSecret seal(String secret);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    String open(SealedSecret sealed);
}
