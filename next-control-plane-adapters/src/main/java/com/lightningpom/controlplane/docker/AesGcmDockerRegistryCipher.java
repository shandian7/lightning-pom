package com.lightningpom.controlplane.docker;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * The registry half of the shared envelope. The plaintext is a versioned pair of base64 fields rather than a
 * serialized object, so a row sealed by an older build can only be read as the two strings it was written as.
 */
public final class AesGcmDockerRegistryCipher implements DockerRegistryCipher {

    private static final String SHAPE = "R1:";

    private final AesGcmBox box;

    public AesGcmDockerRegistryCipher(byte[] key) {
        this(new CredentialKeyring(Map.of(1, key), 1));
    }

    public AesGcmDockerRegistryCipher(CredentialKeyring keys) {
        this.box = new AesGcmBox(keys, "registry credential");
    }

    @Override
    public SealedSecret seal(DockerRegistryCredentials credentials) {
        return box.seal(SHAPE + base64(credentials.username()) + ":" + base64(credentials.secret()));
    }

    @Override
    public DockerRegistryCredentials open(SealedSecret sealed) {
        String plain = box.open(sealed);
        if (!plain.startsWith(SHAPE)) {
            throw new IllegalStateException("the stored registry credential is not in a shape this build knows");
        }
        int split = plain.indexOf(':', SHAPE.length());
        if (split < 0) {
            throw new IllegalStateException("the stored registry credential is malformed");
        }
        try {
            return new DockerRegistryCredentials(
                    utf8(plain.substring(SHAPE.length(), split)), utf8(plain.substring(split + 1)));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("the stored registry credential is malformed", e);
        }
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String utf8(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
