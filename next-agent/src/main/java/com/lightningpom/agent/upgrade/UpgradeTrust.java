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
package com.lightningpom.agent.upgrade;

import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * The agent's LOCAL trust anchor for self-upgrade. The public key is configured on the machine
 * ({@code --upgradePublicKey=}); it is never taken from the control plane, because a control plane that could
 * supply its own key could replace every machine that trusts it.
 *
 * <p>The offer carries a copy of the key the control plane used. {@link #matchesCopy} compares it to this anchor
 * so a misconfigured deployment is caught before fifteen megabytes move; {@link #verify} then checks the package
 * signature against the anchor itself. A copy that matches but a signature that fails is still a refusal — the
 * copy is a courtesy, the anchor is the trust.
 */
public final class UpgradeTrust {

    private final PublicKey publicKey;
    private final OpaqueBytes encoded;

    private UpgradeTrust(PublicKey publicKey, OpaqueBytes encoded) {
        this.publicKey = publicKey;
        this.encoded = encoded;
    }

    /** Parses a Base64 X.509 SubjectPublicKeyInfo Ed25519 key, the same shape the control plane configures. */
    public static UpgradeTrust parse(String base64) {
        if (base64 == null || base64.isBlank()) {
            return null;
        }
        try {
            byte[] der = Base64.getDecoder().decode(base64.trim());
            PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
            return new UpgradeTrust(key, OpaqueBytes.of(der));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("the upgrade public key is not a base64 X.509 Ed25519 key", e);
        }
    }

    /** True when the offer's key copy is byte-for-byte this anchor. Constant-time, so a mismatch is not timed. */
    public boolean matchesCopy(OpaqueBytes copy) {
        return encoded.matchesConstantTime(copy);
    }

    /**
     * Verifies a package against the local anchor. The file is fed to the signature in chunks, so a package
     * at the size ceiling costs a buffer rather than the heap.
     */
    public boolean verify(Path packageFile, OpaqueBytes signature) throws IOException {
        try (var in = Files.newInputStream(packageFile)) {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(publicKey);
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                verifier.update(buffer, 0, read);
            }
            return verifier.verify(signature.bytes());
        } catch (GeneralSecurityException e) {
            return false;
        }
    }
}
