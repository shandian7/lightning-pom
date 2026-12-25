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

import com.lightningpom.protocol.OpaqueBytes;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

/** The one accepted public-key encoding at the enrollment boundary. */
public final class AgentPublicKeys {

    private static final String ALGORITHM = "Ed25519";
    private static final int SPKI_BYTES = 44;
    private static final byte[] SPKI_PREFIX = {0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00};

    private AgentPublicKeys() {}

    /** Returns the canonical lower-case hex form, or refuses the key without echoing it. */
    public static String parse(String encoded) {
        try {
            OpaqueBytes bytes = OpaqueBytes.fromHex(encoded);
            byte[] der = bytes.bytes();
            if (der.length != SPKI_BYTES
                    || !Arrays.equals(der, 0, SPKI_PREFIX.length, SPKI_PREFIX, 0, SPKI_PREFIX.length)) {
                throw new InvalidAgentPublicKeyException();
            }
            PublicKey key = KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(der));
            if (!Arrays.equals(der, key.getEncoded())) {
                throw new InvalidAgentPublicKeyException();
            }
            return bytes.toHex();
        } catch (IllegalArgumentException | GeneralSecurityException malformed) {
            if (malformed instanceof InvalidAgentPublicKeyException invalid) {
                throw invalid;
            }
            throw new InvalidAgentPublicKeyException();
        }
    }
}
