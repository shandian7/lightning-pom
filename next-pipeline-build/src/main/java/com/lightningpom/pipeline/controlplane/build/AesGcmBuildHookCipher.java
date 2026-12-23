package com.lightningpom.pipeline.controlplane.build;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.credential.CredentialKeyring;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/** The hook secret in the shared envelope: one versioned base64 field, no plaintext column. */
public final class AesGcmBuildHookCipher implements BuildHookCipher {

    private static final String SHAPE = "H1:";

    private final AesGcmBox box;

    public AesGcmBuildHookCipher(byte[] key) {
        this(new CredentialKeyring(Map.of(1, key), 1));
    }

    public AesGcmBuildHookCipher(CredentialKeyring keys) {
        this.box = new AesGcmBox(keys, "build hook secret");
    }

    @Override
    public SealedSecret seal(String secret) {
        return box.seal(SHAPE + Base64.getEncoder().encodeToString(secret.getBytes(StandardCharsets.UTF_8)));
    }

    @Override
    public String open(SealedSecret sealed) {
        String plain = box.open(sealed);
        if (!plain.startsWith(SHAPE)) {
            throw new IllegalStateException("the stored hook secret is not in a shape this build knows");
        }
        return new String(Base64.getDecoder().decode(plain.substring(SHAPE.length())), StandardCharsets.UTF_8);
    }
}
