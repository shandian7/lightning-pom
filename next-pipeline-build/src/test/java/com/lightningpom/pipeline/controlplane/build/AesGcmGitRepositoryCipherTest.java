package com.lightningpom.pipeline.controlplane.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.GitCredentials;
import org.junit.jupiter.api.Test;

/** The envelope round trip: what was sealed opens to the same credential, and a foreign shape refuses. */
class AesGcmGitRepositoryCipherTest {

    private final AesGcmGitRepositoryCipher cipher = new AesGcmGitRepositoryCipher(new byte[32]);

    @Test
    void aPasswordCredentialRoundTrips() {
        SealedSecret sealed = cipher.seal(new GitCredentials("ops", "hunter2", null));
        GitCredentials opened = cipher.open(sealed);
        assertEquals("ops", opened.username());
        assertEquals("hunter2", opened.password());
        assertNull(opened.privateKey());
    }

    @Test
    void aPrivateKeyCredentialRoundTrips() {
        SealedSecret sealed = cipher.seal(new GitCredentials("ops", null, "key material"));
        GitCredentials opened = cipher.open(sealed);
        assertNull(opened.password());
        assertEquals("key material", opened.privateKey());
    }

    @Test
    void oneThatIsNotAnEnvelopeShapeIsRefusedRatherThanMisread() {
        assertThrows(IllegalStateException.class, () -> cipher.open(new SealedSecret("not-ours", 1)));
    }
}
