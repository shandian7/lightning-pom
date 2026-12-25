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
package com.lightningpom.pipeline.controlplane.build;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.credential.CredentialKeyring;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * The repository half of the shared envelope. The plaintext is a versioned triple of base64 fields -
 * username, password and private key, the last two exactly one of which is present - so a row sealed by an
 * older build can only be read as the three strings it was written as. The username rides in the envelope
 * as well as in the column for the same reason the registry's does: what a clone needs is one opened value,
 * not a join.
 */
public final class AesGcmGitRepositoryCipher implements GitRepositoryCipher {

    private static final String SHAPE = "G1:";

    private final AesGcmBox box;

    public AesGcmGitRepositoryCipher(byte[] key) {
        this(new CredentialKeyring(Map.of(1, key), 1));
    }

    public AesGcmGitRepositoryCipher(CredentialKeyring keys) {
        this.box = new AesGcmBox(keys, "repository credential");
    }

    @Override
    public SealedSecret seal(GitCredentials credentials) {
        String password = credentials.password() == null ? "" : base64(credentials.password());
        String key = credentials.privateKey() == null ? "" : base64(credentials.privateKey());
        return box.seal(SHAPE + base64(credentials.username()) + ":" + password + ":" + key);
    }

    @Override
    public GitCredentials open(SealedSecret sealed) {
        String plain = box.open(sealed);
        if (!plain.startsWith(SHAPE)) {
            throw new IllegalStateException("the stored repository credential is not in a shape this build knows");
        }
        String[] parts = plain.substring(SHAPE.length()).split(":", -1);
        if (parts.length != 3) {
            throw new IllegalStateException("the stored repository credential is malformed");
        }
        try {
            return new GitCredentials(utf8(parts[0]), utf8OrEmpty(parts[1]), utf8OrEmpty(parts[2]));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("the stored repository credential is malformed", e);
        }
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String utf8(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static String utf8OrEmpty(String value) {
        return value.isEmpty() ? null : new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }
}
