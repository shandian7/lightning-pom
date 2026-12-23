package com.lightningpom.asset.controlplane.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.crypto.AesGcmDockerRegistryCipher;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class AesGcmDockerRegistryCipherTest {

    private static final byte[] KEY = key((byte) 11);
    private static final byte[] OTHER = key((byte) 13);

    private static byte[] key(byte fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, fill);
        return key;
    }

    @Test
    void aUsernameAndSecretRoundTripAndTheEnvelopeChangesEveryTime() {
        AesGcmDockerRegistryCipher cipher = new AesGcmDockerRegistryCipher(KEY);
        DockerRegistryCredentials credentials = new DockerRegistryCredentials("ops", "hunter2");

        SealedSecret first = cipher.seal(credentials);
        SealedSecret second = cipher.seal(credentials);

        assertEquals(credentials, cipher.open(first));
        assertTrue(first.ciphertext().startsWith("v1:"));
        assertFalse(first.ciphertext().contains("hunter2"));
        assertNotEquals(first.ciphertext(), second.ciphertext());
    }

    @Test
    void anotherKeyCannotOpenTheRowAndNeitherPrintsTheSecret() {
        SealedSecret sealed = new AesGcmDockerRegistryCipher(KEY).seal(new DockerRegistryCredentials("ops", "hunter2"));

        assertThrows(IllegalStateException.class, () -> new AesGcmDockerRegistryCipher(OTHER).open(sealed));
        assertFalse(new DockerRegistryCredentials("ops", "hunter2").toString().contains("hunter2"));
        assertFalse(sealed.toString().contains(sealed.ciphertext()));
    }
}
