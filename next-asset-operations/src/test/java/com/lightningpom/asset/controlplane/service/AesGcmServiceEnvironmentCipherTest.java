package com.lightningpom.asset.controlplane.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.asset.SealedSecret;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AesGcmServiceEnvironmentCipherTest {

    private static final byte[] KEY = new byte[32];

    private final AesGcmServiceEnvironmentCipher cipher = new AesGcmServiceEnvironmentCipher(KEY);

    @Test
    void theWholeMapRoundTripsIncludingSeparatorsAndNewlines() {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("PLAIN", "value");
        environment.put("WITH_EQUALS", "a=b=c");
        environment.put("WITH_SEMICOLON", "one;two");
        environment.put("MULTILINE", "line one\nline two");
        environment.put("EMPTY", "");

        Map<String, String> opened = cipher.open(cipher.seal(environment));

        assertEquals(environment, opened);
    }

    @Test
    void anEnvelopeFromAnotherKeyIsRefused() {
        SealedSecret sealed = cipher.seal(Map.of("A", "B"));
        byte[] otherKey = new byte[32];
        otherKey[0] = 1;
        AesGcmServiceEnvironmentCipher other = new AesGcmServiceEnvironmentCipher(otherKey);

        assertThrows(IllegalStateException.class, () -> other.open(sealed));
    }
}
