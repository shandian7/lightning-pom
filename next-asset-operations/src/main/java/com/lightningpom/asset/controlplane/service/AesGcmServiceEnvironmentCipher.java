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

import com.lightningpom.asset.core.service.ServiceEnvironmentCipher;
import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A service's environment in the shared envelope. The map is encoded as {@code E1:} followed by
 * {@code base64(key),base64(value)} entries joined by semicolons. Neither separator is in the base64 alphabet,
 * so a value may contain any character the payload allows (newlines, {@code =}, semicolons) without inventing a
 * second escaping rule. The nonce, tag and key version live in {@link AesGcmBox}, the same envelope every other
 * secret uses.
 */
public final class AesGcmServiceEnvironmentCipher implements ServiceEnvironmentCipher {

    private static final String SHAPE = "E1:";

    private final AesGcmBox box;

    public AesGcmServiceEnvironmentCipher(byte[] key) {
        this(new CredentialKeyring(Map.of(1, key), 1));
    }

    public AesGcmServiceEnvironmentCipher(CredentialKeyring keys) {
        this.box = new AesGcmBox(keys, "service environment");
    }

    @Override
    public SealedSecret seal(Map<String, String> environment) {
        StringBuilder plain = new StringBuilder(SHAPE);
        boolean first = true;
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            if (!first) {
                plain.append(';');
            }
            first = false;
            plain.append(base64(entry.getKey())).append(',').append(base64(entry.getValue()));
        }
        return box.seal(plain.toString());
    }

    @Override
    public Map<String, String> open(SealedSecret sealed) {
        String plain = box.open(sealed);
        if (!plain.startsWith(SHAPE)) {
            throw new IllegalStateException("the stored service environment is not in a shape this build knows");
        }
        Map<String, String> environment = new LinkedHashMap<>();
        String body = plain.substring(SHAPE.length());
        if (body.isEmpty()) {
            return environment;
        }
        for (String entry : body.split(";", -1)) {
            int split = entry.indexOf(',');
            if (split <= 0) {
                throw new IllegalStateException("the stored service environment is malformed");
            }
            environment.put(utf8(entry.substring(0, split)), utf8(entry.substring(split + 1)));
        }
        return environment;
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String utf8(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
