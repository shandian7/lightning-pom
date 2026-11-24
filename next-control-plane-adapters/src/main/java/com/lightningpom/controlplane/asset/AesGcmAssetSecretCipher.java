package com.lightningpom.controlplane.asset;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * The asset half of the shared envelope: it encodes a password or a key pair into a versioned string and
 * hands that to {@link AesGcmBox}. The nonce, the tag and the key version live in the box, because the
 * registry cipher needs exactly the same ones.
 */
public final class AesGcmAssetSecretCipher implements AssetSecretCipher {

    private final AesGcmBox box;

    public AesGcmAssetSecretCipher(byte[] key) {
        this(new CredentialKeyring(Map.of(1, key), 1));
    }

    public AesGcmAssetSecretCipher(CredentialKeyring keys) {
        this.box = new AesGcmBox(keys, "asset credential");
    }

    @Override
    public SealedSecret seal(AssetCredentials credentials) {
        return box.seal(encode(credentials));
    }

    @Override
    public AssetCredentials open(SealedSecret sealed) {
        return decode(box.open(sealed));
    }

    private static String encode(AssetCredentials credentials) {
        if (credentials.authType() == AssetAuthType.PASSWORD) {
            return "P:" + base64(credentials.password());
        }
        return "K:" + base64(credentials.passphrase() == null ? "" : credentials.passphrase()) + ":"
                + base64(credentials.privateKey());
    }

    private static AssetCredentials decode(String plain) {
        if (plain.startsWith("P:")) {
            return AssetCredentials.password(utf8(plain.substring(2)));
        }
        if (plain.startsWith("K:")) {
            int split = plain.indexOf(':', 2);
            if (split < 0) {
                throw new IllegalStateException("the stored key credential is malformed");
            }
            return AssetCredentials.privateKey(utf8(plain.substring(split + 1)), utf8(plain.substring(2, split)));
        }
        throw new IllegalStateException("the stored credential is not in a shape this build knows");
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String utf8(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
