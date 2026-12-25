/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
