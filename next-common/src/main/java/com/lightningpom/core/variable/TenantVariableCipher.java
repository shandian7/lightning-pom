package com.lightningpom.core.variable;

import com.lightningpom.core.asset.SealedSecret;

/**
 * Seals and opens one tenant variable's value.
 *
 * <p>The envelope format belongs to the implementation (the same AES-GCM box every other credential uses);
 * this port exists so {@code core} can merge values without knowing how they are stored. A plaintext variable
 * never reaches it - the caller stores the value as written.
 */
public interface TenantVariableCipher {

    SealedSecret seal(String plaintext);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    String open(SealedSecret sealed);
}
