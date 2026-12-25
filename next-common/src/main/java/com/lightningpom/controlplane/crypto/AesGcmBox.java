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
package com.lightningpom.controlplane.crypto;

import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM over a versioned envelope, shared by every stored credential the platform seals.
 *
 * <p>The envelope carries the key version that opens it. New seals use the keyring's active version; opening
 * selects the key by the row's version, so a rotation can move forward without making old rows unreadable.
 * The nonce is fresh per seal and travels with the ciphertext. {@code what} is the word the error sentences use.
 */
public final class AesGcmBox {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final CredentialKeyring keys;
    private final String what;
    private final SecureRandom random = new SecureRandom();

    public AesGcmBox(byte[] key, String what) {
        this(new CredentialKeyring(Map.of(1, key), 1), what);
    }

    public AesGcmBox(CredentialKeyring keys, String what) {
        if (keys == null) {
            throw new IllegalArgumentException("the " + what + " keyring is required");
        }
        this.keys = keys;
        this.what = what;
    }

    public SealedSecret seal(String plain) {
        return seal(plain.getBytes(StandardCharsets.UTF_8), null);
    }

    /**
     * Seals bytes, with optional associated data. The AAD is what attaches a ciphertext to its row: the MFA cipher
     * passes {@code user/<id>}, so a secret copied onto another account does not open. A null AAD is the asset and
     * registry shape, which never had one and whose rows must keep opening.
     */
    public SealedSecret seal(byte[] plain, byte[] aad) {
        int version = keys.activeVersion();
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(keys.active(), "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            if (aad != null) {
                cipher.updateAAD(aad);
            }
            byte[] encrypted = cipher.doFinal(plain);
            byte[] envelope = ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce)
                    .put(encrypted)
                    .array();
            return new SealedSecret("v" + version + ":" + Base64.getEncoder().encodeToString(envelope), version);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cannot seal the " + what, e);
        }
    }

    public String open(SealedSecret sealed) {
        return new String(openBytes(sealed, null), StandardCharsets.UTF_8);
    }

    public byte[] openBytes(SealedSecret sealed, byte[] aad) {
        int version = sealed.keyVersion();
        // The version is the first question: an unknown version is a deployment/configuration fact, not a
        // malformed envelope, and the caller needs to see which version the row names.
        byte[] key = keys.key(version);
        String prefix = "v" + version + ":";
        if (!sealed.ciphertext().startsWith(prefix)) {
            throw new IllegalStateException(
                    "the stored " + what + " is not in the versioned envelope this build writes");
        }
        byte[] envelope;
        try {
            envelope = Base64.getDecoder().decode(sealed.ciphertext().substring(prefix.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("the stored " + what + " is not valid base64", e);
        }
        if (envelope.length <= NONCE_BYTES) {
            throw new IllegalStateException("the stored " + what + " is shorter than its nonce");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, envelope, 0, NONCE_BYTES));
            if (aad != null) {
                cipher.updateAAD(aad);
            }
            return cipher.doFinal(envelope, NONCE_BYTES, envelope.length - NONCE_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(
                    "this deployment's " + what + " key version " + version + " cannot open the stored secret;"
                            + " the row was sealed by another key",
                    e);
        }
    }
}
