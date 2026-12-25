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
package com.lightningpom.system.core.system;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * <p>Shared by the precheck that only records, and by the executor that actually installs. One verifier means
 * a package the precheck accepted and a package the executor accepted are the same object - the alternative is
 * two verifiers drifting apart, where the executor installs something the precheck would have refused.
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

    /** The same digest over a file, read in chunks: a 1 GiB package must never land on the heap. */
    public static String sha256(Path file) throws IOException {
        MessageDigest digest = digest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException noSha) {
            throw new IllegalStateException("SHA-256 is not available", noSha);
        }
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

    /**
     * The same verification over a file, streamed. The executor uses this rather than reading the package into
     * a byte array: the download ceiling is 1 GiB, and a package large enough to matter would otherwise fail
     * the upgrade with an out-of-memory error after a successful download.
     */
    public static boolean verify(Path packageFile, byte[] signature, PublicKey trust) throws IOException {
        if (trust == null) {
            return false;
        }
        if (verifyWith(packageFile, signature, trust)) {
            return true;
        }
        try {
            return verifyWith(packageFile, Base64.getMimeDecoder().decode(signature), trust);
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static boolean verifyWith(Path packageFile, byte[] signature, PublicKey trust) throws IOException {
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(trust);
            try (InputStream in = Files.newInputStream(packageFile)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    verifier.update(buffer, 0, read);
                }
            }
            return verifier.verify(signature);
        } catch (GeneralSecurityException _) {
            return false;
        }
    }
}
