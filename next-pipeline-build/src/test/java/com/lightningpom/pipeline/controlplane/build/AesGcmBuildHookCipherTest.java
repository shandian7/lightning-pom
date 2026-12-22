package com.lightningpom.pipeline.controlplane.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.asset.SealedSecret;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** The hook secret in its envelope: what was sealed opens byte for byte, and a foreign shape refuses. */
class AesGcmBuildHookCipherTest {

    private final AesGcmBuildHookCipher cipher = new AesGcmBuildHookCipher(new byte[32]);

    @Test
    void aSecretRoundTripsWithoutAppearingInTheCiphertext() {
        String secret = "s3cr3t-with-unicode-密钥-and-symbols-!@#";
        SealedSecret sealed = cipher.seal(secret);

        assertEquals(secret, cipher.open(sealed));
        Assertions.assertFalse(sealed.ciphertext().contains(secret), "the envelope is ciphertext, not an encoded copy");
    }

    @Test
    void oneThatIsNotAnEnvelopeShapeIsRefusedRatherThanMisread() {
        assertThrows(IllegalStateException.class, () -> cipher.open(new SealedSecret("not-ours", 1)));
    }
}
