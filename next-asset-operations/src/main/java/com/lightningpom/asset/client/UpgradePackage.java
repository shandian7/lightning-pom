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
package com.lightningpom.asset.client;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * The two checks every upgrade package must pass before it touches an installation: it is the bytes it claims
 * to be (SHA-256), and it was signed by the trust anchor (Ed25519 detached).
 *
 * <p>The verifier lives with the system-config service, which is where the platform upgrade centre reads it.
 * An agent upgrade package is checked by this module with the same rules, so it keeps its own copy of the
 * verifier: one verifier means a package the precheck accepted and a package the executor accepted are the
 * same object, and two verifiers drifting apart is how a package accepted in one place gets refused in
 * another.
 */
public final class UpgradePackage {

    private UpgradePackage() {}

    public static PublicKey parseTrust(String base64) {
        if (base64 == null || base64.isBlank()) {
            return null;
        }
        try {
            return KeyFactory.getInstance("Ed25519")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64.trim())));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("the upgrade public key is not a base64 X.509 Ed25519 key", e);
        }
    }

    public static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(digest().digest(bytes));
    }

    /**
     * Verifies a detached signature. A {@code .sig} file may be base64-wrapped by the release tooling; the raw
     * bytes are tried first, then the base64 reading of the same bytes.
     */
    public static boolean verify(byte[] packageBytes, byte[] signature, PublicKey trust) {
        if (trust == null) {
            return false;
        }
        if (verifyWith(packageBytes, signature, trust)) {
            return true;
        }
        try {
            return verifyWith(packageBytes, Base64.getMimeDecoder().decode(signature), trust);
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static boolean verifyWith(byte[] packageBytes, byte[] signature, PublicKey trust) {
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(trust);
            verifier.update(packageBytes);
            return verifier.verify(signature);
        } catch (GeneralSecurityException _) {
            return false;
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException noSha) {
            throw new IllegalStateException("SHA-256 is not available");
        }
    }
}
