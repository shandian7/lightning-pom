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
package com.lightningpom.core.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.protocol.OpaqueBytes;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class AgentPublicKeysTest {

    @Test
    void acceptsCanonicalSpkiAndNormalizesHexCase() throws Exception {
        String lower = key();
        assertEquals(lower, AgentPublicKeys.parse(lower));
        assertEquals(lower, AgentPublicKeys.parse(lower.toUpperCase()));
    }

    @Test
    void refusesRawKeysWrongAlgorithmsAndTrailingBytes() throws Exception {
        String spki = key();
        byte[] der = OpaqueBytes.fromHex(spki).bytes();
        assertThrows(InvalidAgentPublicKeyException.class, () -> AgentPublicKeys.parse(hex(der, 12, 32)));
        assertThrows(InvalidAgentPublicKeyException.class, () -> AgentPublicKeys.parse("302a300506032b6570032100"));
        assertThrows(InvalidAgentPublicKeyException.class, () -> AgentPublicKeys.parse(hex(der, 0, der.length + 1)));
        assertThrows(InvalidAgentPublicKeyException.class, () -> AgentPublicKeys.parse("not-hex"));
    }

    private static String key() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
        KeyPair pair = generator.generateKeyPair();
        return OpaqueBytes.of(pair.getPublic().getEncoded()).toHex();
    }

    private static String hex(byte[] source, int offset, int length) {
        byte[] copy = new byte[length];
        System.arraycopy(source, offset, copy, 0, Math.min(length, source.length - offset));
        return HexFormat.of().formatHex(copy);
    }
}
