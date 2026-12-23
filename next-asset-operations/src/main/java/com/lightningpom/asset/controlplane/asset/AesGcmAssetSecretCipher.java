package com.lightningpom.asset.controlplane.asset;

import com.lightningpom.controlplane.crypto.CredentialEnvelopes;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.util.Map;

/**
 * The asset half of the shared envelope: it delegates to the platform's common cipher so the asset
 * service and the key-rotation pass cannot drift apart on the format.
 */
public final class AesGcmAssetSecretCipher implements AssetSecretCipher {

    private final CredentialEnvelopes.AssetSecret delegate;

    public AesGcmAssetSecretCipher(byte[] key) {
        this(new CredentialKeyring(Map.of(1, key), 1));
    }

    public AesGcmAssetSecretCipher(CredentialKeyring keys) {
        this.delegate = new CredentialEnvelopes.AssetSecret(keys);
    }

    @Override
    public SealedSecret seal(AssetCredentials credentials) {
        return delegate.seal(credentials);
    }

    @Override
    public AssetCredentials open(SealedSecret sealed) {
        return delegate.open(sealed);
    }
}
