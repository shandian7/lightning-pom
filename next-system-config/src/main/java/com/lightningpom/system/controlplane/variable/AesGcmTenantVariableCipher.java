package com.lightningpom.system.controlplane.variable;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.variable.TenantVariableCipher;

/**
 * A tenant variable's value in the platform's shared envelope (M15-5). One value is one seal, unlike the service
 * environment's map envelope: the variable table stores one row per name, so there is no second encoding rule to
 * invent here - {@link AesGcmBox} already carries the nonce, tag and key version.
 */
public final class AesGcmTenantVariableCipher implements TenantVariableCipher {

    private final AesGcmBox box;

    public AesGcmTenantVariableCipher(CredentialKeyring keys) {
        this.box = new AesGcmBox(keys, "tenant variable");
    }

    @Override
    public SealedSecret seal(String plaintext) {
        return box.seal(plaintext);
    }

    @Override
    public String open(SealedSecret sealed) {
        return box.open(sealed);
    }
}
